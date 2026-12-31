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
        for attempt in (1, 2):          # software-rendered clients sometimes stall while booting next to others
            ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
            ctx.add_cookies([qol.stack.cookie(uid)])
            g = Game(ctx.new_page(), qol.stack.base)
            g.open("/kitpvp/")
            try:
                g.wait_until(lambda: g.in_world, f"{name} in the arena", 240000)
                break
            except AssertionError:
                ctx.close()
                if attempt == 2:
                    raise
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


_CLEAR = {}


def clear_strip(arena):
    """A flat, empty 4-block strip well outside the safe zone (the map has dunes, cacti and trees): feet + head air
    and solid ground under each block. Found once, from the spawn outwards along +x then -x / +z / -z."""
    if "spot" in _CLEAR:
        return _CLEAR["spot"]
    sx, sy, sz = spawn(arena)
    r = state(arena)["radius"]
    y = int(sy)

    def ok(x, z):
        return (arena.block(x, y, z, world=WORLD)["type"] == "air" and arena.block(x, y + 1, z, world=WORLD)["type"] == "air"
                and arena.block(x, y - 1, z, world=WORLD)["type"] not in ("air", "cactus", "water", "lava"))
    for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        for d in range(int(r) + 8, int(r) + 40):
            x0, z0 = int(sx) + dx * d, int(sz) + dz * d
            if all(ok(x0 + dx * i, z0 + dz * i) for i in range(4)):
                _CLEAR["spot"] = (x0 + 0.5, float(y), z0 + 0.5, dx, dz)
                return _CLEAR["spot"]
    raise AssertionError("no clear strip on the map")


def outside(arena, dx=0.0):
    """A clear spot outside the safe zone; dx = blocks further along the strip (max 3)."""
    x, y, z, ux, uz = clear_strip(arena)
    return x + ux * dx, y, z + uz * dx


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
    d.grab()                                              # keys before the game has focus are lost
    d.page.keyboard.press("1")
    d.page.wait_for_timeout(200)
    d.open_screen(d.use)
    d.click(d.container_slot_xy(1, slot))
    wait_for(lambda: me(arena, d.name)["kit"] != "", f"{d.name} got a kit", 10)
    d.page.wait_for_timeout(400)


def test_the_page_lands_on_the_arena_not_the_smp(qol, arena, fighters):
    assert fighters[FIGHTER].g.js("() => window.__minecraftWebServer").endswith("/connect/kitpvp")
    m = arena.run("list", expect=r"There are (\d+) of a max")
    assert int(m.group(1)) == 2
    s = state(arena)
    assert s["installed"] and not s["autosave"], "frozen map"
    assert s["border"] == 173, "world border right on the 173-block arena's outer wall (no strip behind it)"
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
    since = arena.mark
    x0 = arena.player(FIGHTER)["x"]
    # the slow software-rendered client sometimes drops a held key after a teleport or walks slowly late in a long run
    # (seen 2026-12-10): walk until the edge answers; the point of the test is the kit rule, not key timing
    for _ in range(3):
        d.walk("w", 1500)
        if any(m["key"] == "kitpvp-need-kit" for m in arena.logs("SMPMSG", since)):
            break
    assert abs(arena.player(FIGHTER)["x"] - x0) >= 0.3, "the fighter never moved"
    assert me(arena, FIGHTER)["safe"], "walked out without a kit"
    assert any(m["key"] == "kitpvp-need-kit" for m in arena.logs("SMPMSG", since))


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
    rx, ry, rz = outside(arena, 2)
    put(arena, RIVAL, (rx, ry, rz))
    import math
    d.aim(math.floor(ox), int(oy), math.floor(oz), at=(math.floor(rx), int(ry), math.floor(rz)), stand_y=oy, dy=1.2)
    time.sleep(0.5)
    before = arena.player(RIVAL)["health"]
    d.screenshot("kitpvp-melee")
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
    time.sleep(3)                                        # vanilla's 3 s of invulnerability after a respawn
    before = arena.player(FIGHTER)["health"]
    arena.run(f"damage {FIGHTER} 1 minecraft:player_attack by {RIVAL}")
    wait_for(lambda: arena.player(FIGHTER)["health"] < before, "the hit landed", 5)
    kills = me(arena, RIVAL)["kills"]
    arena.run(f"damage {FIGHTER} 1000 minecraft:fall")
    wait_for(lambda: not arena.player(FIGHTER)["dead"], "respawned", 10)
    assert me(arena, RIVAL)["kills"] == kills + 1


def test_standing_close_still_pushes_here(arena, fighters):
    """Only Brawl turns it off (BrawlPushing), and TAB's config is shared: here the two part, each moved by their own client."""
    tags = arena.test("tab", FIGHTER)["tags"]
    assert {tags[n]["pushes"] for n in (FIGHTER, RIVAL)} == {"ALWAYS"}, tags
    lent = []
    for n in (FIGHTER, RIVAL):                           # (without one nobody gets out of the safe zone)
        if not me(arena, n)["kit"]:
            give_kit(arena, fighters[n])
            lent.append(n)
    x, y, z, ux, uz = clear_strip(arena)
    for gap in (0.3, 0.5):
        arena.run(f"tp {RIVAL} {x + ux * (1 + gap)} {y} {z + uz * (1 + gap)}")
        arena.run(f"tp {FIGHTER} {x + ux} {y} {z + uz}")
        time.sleep(2)
        a, c = arena.player(FIGHTER), arena.player(RIVAL)
        apart = abs(a["x"] - c["x"]) + abs(a["z"] - c["z"])
        print(f"from {gap} to {apart:.2f} apart")
        assert apart > 0.6, (gap, a, c)
    for n in lent:                                       # as they were: the next tests give kits themselves
        fighters[n].chat("/spawn")
        wait_for(lambda: me(arena, n)["kit"] == "", f"{n}'s kit is gone again", 10)


def test_smp_commands_are_gone_and_spawn_resets_the_kit(arena, fighters):
    d = fighters[RIVAL]
    since = arena.mark
    d.chat("/warp")
    assert any(m["key"] == "kitpvp-not-here" for m in arena.logs("SMPMSG", since))
    since = arena.mark
    d.chat("/smppolish:warp")                       # the namespaced form is blocked too
    assert any(m["key"] == "kitpvp-not-here" for m in arena.logs("SMPMSG", since))
    tree = set(arena.test("tree", RIVAL)["commands"])
    vanilla = {"?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w"}
    assert tree == vanilla | {"kit", "spawn"}, sorted(tree ^ (vanilla | {"kit", "spawn"}))
    # hidden is not enough: without a permission plugin Bukkit lets everyone run these (they listed the plugins)
    n = len(d.g.console)
    for cmd in ("/plugins", "/version", "/bukkit:pl", "/about"):
        d.chat(cmd)
    d.page.wait_for_timeout(1500)
    from qol_fixtures import chat_lines
    lines = chat_lines(d.g, n)
    assert sum("Unknown or incomplete command" in l for l in lines) == 4 and not any("Plugins" in l or "Paper" in l for l in lines), lines
    assert me(arena, RIVAL)["kit"] == "archer"
    put(arena, RIVAL, outside(arena))
    d.chat("/spawn")
    wait_for(lambda: me(arena, RIVAL)["kit"] == "", "/spawn reset the kit", 10)
    assert me(arena, RIVAL)["safe"]


def count(arena, name, item):
    return sum(v["amount"] for v in arena.inv(name)["slots"].values() if v["type"] == item)


def projectiles(arena, kind):
    return arena.run(f"execute if entity @e[type={kind}]", expect=r"Test (passed|failed)").group(1) == "passed"


def test_no_shooting_out_of_the_safe_zone(arena, fighters):
    """Owner (2026-12-05): a bow fired from spawn, or a wind charge (its burst pushes without a hit), from safety."""
    x, y, z = spawn(arena)
    # the rival (no kit after /spawn): archer; full draw + release, real input
    give_kit(arena, fighters[RIVAL], 1)
    put(arena, RIVAL, (x, y, z), face=(x + 10, y + 2, z))
    r = fighters[RIVAL]
    r.grab()
    r.page.keyboard.press("1")
    arena.run("kill @e[type=arrow]")
    since = arena.mark
    r.page.mouse.down(button="right")
    r.page.wait_for_timeout(1300)
    r.page.mouse.up(button="right")
    time.sleep(0.8)
    assert not projectiles(arena, "arrow"), "an arrow left the safe zone"
    assert any(m["key"] == "kitpvp-safe" and m["to"] == RIVAL for m in arena.logs("SMPMSG", since))
    # the fighter (no kit since the fall): mace, throw a wind charge
    give_kit(arena, fighters[FIGHTER], 4)
    put(arena, FIGHTER, (x, y, z), face=(x + 10, y + 1, z))
    f = fighters[FIGHTER]
    held = count(arena, FIGHTER, "wind_charge")
    assert held == 8
    slot = next(int(k) for k, v in arena.inv(FIGHTER)["slots"].items() if v["type"] == "wind_charge")
    f.grab()
    f.page.keyboard.press(str(slot + 1))
    f.page.wait_for_timeout(200)
    f.use()
    time.sleep(0.8)
    assert not projectiles(arena, "wind_charge"), "a wind charge left the safe zone"
    assert count(arena, FIGHTER, "wind_charge") == held, "the blocked throw used one up"
    # outside it works
    put(arena, FIGHTER, outside(arena), face=(outside(arena, 3)[0], y + 1, outside(arena, 3)[2]))
    f.use()
    wait_for(lambda: count(arena, FIGHTER, "wind_charge") == held - 1, "a wind charge thrown outside", 5)
    arena.run("kill @e[type=wind_charge]")                # still flying: not a mob for the next test


def test_nobody_gets_over_the_wall_or_above_the_ceiling(arena, fighters):
    """Owner (2026-12-05): wind charges got him over the 37-block outer wall into a strip behind it."""
    assert state(arena)["border"] == 173
    # behind the west wall (x -1026) is outside the border now: vanilla pushes nobody there, so check the math
    x1, z1, x2, z2 = (int(v) for v in "-1026 -176 -854 -4".split())
    assert (x1 + x2 + 1) / 2 - 173 / 2 == x1 and (x1 + x2 + 1) / 2 + 173 / 2 == x2 + 1
    # the ceiling: levitation (like a chain of wind charges) stops at ceiling-y
    ox, oy, oz = outside(arena)
    put(arena, FIGHTER, (ox, 36, oz))
    since = arena.mark
    arena.run(f"effect give {FIGHTER} minecraft:levitation 4 30 true")
    time.sleep(3.5)
    arena.run(f"effect clear {FIGHTER}")
    assert arena.player(FIGHTER)["y"] <= 40.5, "went above the ceiling"
    assert any(m["key"] == "kitpvp-ceiling" for m in arena.logs("SMPMSG", since))
    put(arena, FIGHTER, spawn(arena))


def test_no_mobs_from_the_old_map(arena, fighters):
    m = arena.run("execute if entity @e[type=!player,type=!item_frame,type=!armor_stand,type=!painting]",
                  expect=r"Test (passed|failed)")
    assert m.group(1) == "failed", "a mob from the map is still there"


def test_the_map_is_void_outside_and_frozen(arena, fighters):
    assert not arena.block(-943, 3, -99, world=WORLD)["type"].endswith("air"), "the arena's floor"
    for x, z in ((-1300, -90), (-600, -90), (-940, 300)):
        for y in (-60, 0, 3, 40):
            assert arena.block(x, y, z, world=WORLD)["type"] == "air", f"{x} {y} {z} generated"
    assert not state(arena)["autosave"]
    arena.run("gamerule locator_bar", expect=r"locator_bar.*false")       # WorldRules: no player dots on the XP bar


def test_stats_reach_the_page(qol, arena, fighters):
    import json
    snap = json.loads(arena.test("state", "stats-export", "now")["json"])
    assert snap["server"] == "kitpvp"
    rows = {p["name"]: p for p in snap["players"]}
    assert rows[FIGHTER]["kills"] >= 5 and rows[FIGHTER]["bestStreak"] == 5 and rows[RIVAL]["bounties"] == 1
    import urllib.request
    import stack as stack_mod
    f = stack_mod.STACK / "stats-kitpvp.json"           # what the gateway keeps for /stats (posted every minute)
    deadline = time.time() + 100
    def fresh():                                         # this run's numbers (an earlier run's file can linger)
        try:
            rows = {p["name"]: p for p in json.loads(f.read_text())["players"]}
        except (OSError, ValueError, KeyError):
            return False
        return rows.get(FIGHTER, {}).get("kills", 0) >= 5 and rows.get(RIVAL, {}).get("bounties", 0) == 1
    while not fresh():
        assert time.time() < deadline, "kitpvp numbers never reached the gateway"
        time.sleep(3)
    req = urllib.request.Request(f"http://127.0.0.1:{qol.stack.ports['gateway']}/stats?s=kitpvp",
                                 headers={"Cookie": f"smp_session={qol.stack.cookie(KITPVP_PLAYERS[0][0])['value']}"})
    page = urllib.request.urlopen(req, timeout=10).read().decode()
    import re
    (stack_mod.STACK / "shots" / "kitpvp-stats.html").write_text(page)
    assert "best streak" in page and FIGHTER in page and '<li class="me">' in page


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
    since = arena.mark
    def hit():                                           # under load the tp / hurt cooldown can swallow one hit (flake)
        if not me(arena, RIVAL)["tagged"]:
            arena.run(f"damage {RIVAL} 2 minecraft:player_attack by {FIGHTER}")
        return me(arena, RIVAL)["tagged"]
    wait_for(hit, "the rival in combat", 10)
    fighters[RIVAL].page.close()                          # rage quit
    wait_for(lambda: RIVAL not in state(arena)["players"], "the rival left", 20)
    assert me(arena, FIGHTER)["kills"] == kills + 1
    assert any(m["key"] == "kitpvp-combat-log" for m in arena.logs("SMPMSG", since))
    assert any(e.get("loggedOut") and e["player"] == RIVAL for e in arena.logs("SMPKITPVP", since))
    import json
    rows = {p["name"]: p for p in json.loads(arena.test("state", "stats-export", "now")["json"])["players"]}
    assert rows[RIVAL]["deaths"] == deaths + 1


def test_the_input_badge_shows_in_the_arena_tab_list(qol, arena, fighters):
    """TAB on the arena too (owner 2026-12-23, the same tab menu everywhere): the badge is TAB's tab prefix
    (%smppolish_input%, U+E101 = controller), read off what the fighter's client is sent (TabTap)."""
    g = fighters[FIGHTER].g
    g.js("""() => {
      window.__pad = {axes: [0, 0, 0, 0], buttons: new Array(17).fill(0)};
      navigator.getGamepads = function () { const p = window.__pad;
        return [{id: 'test pad', index: 0, connected: true, mapping: 'standard', timestamp: performance.now(),
                 axes: p.axes.slice(), buttons: p.buttons.map(v => ({value: v, pressed: v > 0.5}))}]; };
    }""")
    time.sleep(0.5)                                    # the pad is seen at rest first: a stick that starts off-centre is drift
    g.js("() => { window.__pad.axes = [0, 0, 0.8, 0]; }")
    try:
        def row():
            return arena.test("tab", FIGHTER)["list"].get(FIGHTER, "")
        wait_for(lambda: row().startswith("\ue101 "), "the controller badge", 30)
        assert row().startswith("\ue101 " + FIGHTER + "  ⚔ "), row()
    finally:
        g.js("() => { window.__pad.axes = [0, 0, 0, 0]; }")



def test_muting_in_the_arena_puts_nothing_in_the_name(arena, fighters):
    """The mic is drawn beside name tags by each client since 2026-12-23 (SmpVoiceTags); it used to be TAB's tag suffix
    (U+E104 = muted), which showed in chat too. The arena's server still learns the state (gateway → VoicePositions),
    but no name carries a glyph: TabTap reads what the fighter's client is sent."""
    d = fighters[FIGHTER]
    d.close_any_screen()
    d.g.js("() => window.__smpVoice.set('on', 'true')")
    import json
    wait_for(lambda: json.loads(d.g.js("() => window.__smpVoice.debug()"))["ws"], "voice socket open", 20)

    def mark():
        return arena.test("state", "voice-tags").get(FIGHTER, {}).get("mark")
    d.page.keyboard.press("m")
    try:
        wait_for(lambda: mark() == "muted", f"the arena knows: {arena.test('state', 'voice-tags')}", 10)
        t = json.dumps(arena.test("tab", FIGHTER), ensure_ascii=False)
        assert "\ue103" not in t and "\ue104" not in t, t
    finally:
        d.page.keyboard.press("m")
    wait_for(lambda: mark() == "", "unmuted", 10)


def test_a_phone_hops_from_the_smp_to_the_arena_cleanly(qol, arena):
    """Owner (iPhone): Server Links → kitpvp joined, then the page reloaded by itself (memory: the old game was still
    loaded). The hop now disconnects first ("Switching servers", the smp logs us out), then location.replace."""
    from qol_fixtures import PLAYERS
    name = "smpthird"
    qol.forget(name)
    uid = next(u for u, n in PLAYERS if n == name)
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, is_mobile=True, has_touch=True)
    ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'vad'})) } catch (e) {}")

    def where():
        try:
            return page.evaluate("() => [location.pathname, history.length, performance.timeOrigin]")
        except Exception:                                   # mid-navigation
            return None
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        page = ctx.new_page()
        g = Game(page, qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the smp")
        page.wait_for_timeout(2000)
        _, hist, doc = where()
        # the page's 4 s fallback (smp-guard hop) is a setTimeout: mark it, so a switch the fallback made is told apart
        # from one the game made after its disconnect, on a fast machine or a starved one alike (12-21: wall time alone
        # failed at 4.7 s on a loaded test machine although the game did it)
        page.evaluate("""() => { const st = window.setTimeout;
            window.setTimeout = function (f, ms, ...a) {
                if (ms === 4000 && typeof f === 'function') { const g = f; f = function () {
                    console.log('[test] hop fallback fired'); return g.apply(this, arguments); }; }
                return st.call(this, f, ms, ...a); }; }""")
        page.evaluate("() => window.__smpOpen(location.origin + '/kitpvp/')")   # what the game's link opener calls
        wait_for(lambda: (where() or [""])[0] == "/kitpvp/", "the page to switch", 15)
        assert any("[smp] hop: disconnecting" in line for line in g.console), "the game didn't disconnect first"
        assert not any("[test] hop fallback fired" in line for line in g.console), "the 4 s fallback switched the page, not the game"
        wait_for(lambda: name in state(arena)["players"], "on the arena", 120)
        assert name not in qol.con.run("list", expect=r"online:(.*)").group(1)  # the smp let go of us
        path, hist2, doc2 = where()
        assert hist2 == hist, (hist, hist2)                                      # replaced: nothing kept for "back"
        page.wait_for_timeout(5000)
        assert where()[2] == doc2                                                # same document: no reload after joining
    finally:
        ctx.close()


def test_zone_box_from_two_corners_replaces_the_circle(arena, fighters):
    """/kitpvp zone pos1 + pos2 (owner, 2026-12-09): the safe zone becomes exactly that box; clear = the circle again."""
    sx, sy, sz = spawn(arena)
    bx, bz = int(sx // 1), int(sz // 1)
    try:
        put(arena, FIGHTER, (bx - 3 + 0.5, sy, bz - 12 + 0.5))
        arena.run(f"execute as {FIGHTER} run kitpvp zone pos1")
        put(arena, FIGHTER, (bx + 3 + 0.5, sy, bz + 12 + 0.5))
        arena.run(f"execute as {FIGHTER} run kitpvp zone pos2")
        wait_for(lambda: state(arena)["zone"] == [bx - 3, bz - 12, bx + 3, bz + 12], "zone saved")
        put(arena, FIGHTER, (bx + 0.5, sy, bz + 11.5))         # in the box, outside the r=9 circle
        assert me(arena, FIGHTER)["safe"]
        put(arena, FIGHTER, (bx + 5.5, sy, bz + 0.5))          # in the circle, outside the box
        assert not me(arena, FIGHTER)["safe"]
    finally:
        arena.run(f"execute as {FIGHTER} run kitpvp zone clear")
        wait_for(lambda: state(arena)["zone"] is None, "back to the circle")
        put(arena, FIGHTER, (sx, sy, sz))
