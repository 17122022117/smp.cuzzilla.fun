"""Season 0 museum: last year's world on its OWN server, reached from the site's /season0/ page (never from the SMP).

The stack runs a second Paper (the museum) next to the SMP, behind the same gateway + Velocity, when the gitignored
fixture exists (a slice of the real old world around its spawn, copied from the homelab's prepared world into
client/test/stack/fixtures/season0; docs/QOL3-PLAN.md M). Without it these tests are skipped.
"""
import time

import pytest

from conftest import Game
from qol_fixtures import MUSEUM_PLAYER, SEASON0_FIXTURE, SEASON0_OWNER, VIEW, WORLD

pytestmark = pytest.mark.skipif(not SEASON0_FIXTURE.is_dir(), reason="no Season 0 fixture (private, not in the repo)")
NAME = MUSEUM_PLAYER[1]


@pytest.fixture(scope="module")
def visitor(qol):
    """A real browser on /season0/ (the same client files as /game/; its page guard connects to /connect/season0)."""
    qol.park_all()                 # the smp pages wait closed: a starved visitor page dropped its chat keys
    from qol_fixtures import cap_frames
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(MUSEUM_PLAYER[0])])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open("/season0/")
    g.wait_until(lambda: g.in_world, "the visitor in season 0", 240000)
    g.page.wait_for_timeout(2000)
    yield g
    ctx.close()


@pytest.fixture
def museum(qol):
    return qol.stack.museum


def chat(g, text):
    """Open chat, type, send: waiting for the chat screen to open and to close again (a busy page that missed the
    `t` or the Enter left every later command typed into the wrong place)."""
    for _ in range(3):
        n = len(g.screens)
        g.page.keyboard.press("t")
        deadline = time.time() + 5
        while time.time() < deadline and "ChatScreen" not in g.screens[n:]:
            g.page.wait_for_timeout(100)
        if "ChatScreen" in g.screens[n:]:
            break
    g.page.wait_for_timeout(200)
    g.page.keyboard.type(text)
    g.page.keyboard.press("Enter")
    deadline = time.time() + 5
    while time.time() < deadline and g.screens and g.screens[-1] == "ChatScreen":
        g.page.wait_for_timeout(100)
    g.page.wait_for_timeout(300)


def where(museum):
    return museum.player(NAME)


def wait_for(cond, what, timeout=30):     # 30 s: the full suite runs this on a busy machine (12-16 flakes at 15 s)
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


def chat_until(visitor, line, cond, what, tries=2, timeout=15):
    """Type a command and wait for its effect; type it once more if a loaded client dropped it."""
    for i in range(tries):
        chat(visitor, line)
        deadline = time.time() + timeout
        while time.time() < deadline:
            if cond():
                return
            time.sleep(0.3)
    raise AssertionError(what)


def test_the_page_lands_on_the_museum_server_not_the_smp(qol, museum, visitor):
    assert visitor.js("() => window.__minecraftWebServer").endswith("/connect/season0")
    m = museum.run("list", expect=r"There are (\d+) of a max")
    assert int(m.group(1)) == 1
    # who is on the smp right now (the account is shared with other tests, so its log lines prove nothing)
    assert NAME not in qol.con.run("list", expect=r"There are \d+ of a max.*").group(0)
    s = museum.test("state", "season0")
    assert {w["name"] for w in s["worlds"]} >= {"season0"} and all(not w["autosave"] for w in s["worlds"]), s
    assert s["landmarks"] == ["farm", "netherhub", "spawnhall"] and s["dates"] == "21 feb – 7 mar 2026"


def test_spectator_at_the_old_spawn_and_mode_changes_are_refused(museum, visitor):
    p = where(museum)
    assert p["world"] == "season0" and p["gamemode"] == "SPECTATOR", p
    assert abs(p["x"] - 160.5) < 2 and abs(p["z"] - (-175.5)) < 2, p
    museum.run(f"gamemode survival {NAME}")
    time.sleep(0.5)
    assert where(museum)["gamemode"] == "SPECTATOR"
    welcome = [m for m in museum.logs("SMPMSG") if m["to"] == NAME and m["key"] in ("season0-welcome", "season0-welcome-short")]
    assert welcome[0]["key"] == "season0-welcome", welcome                    # (whole the first time, short after that)
    assert all(m["key"] == "season0-welcome-short" for m in welcome[1:]), welcome
    from qol_fixtures import Brand
    Brand().assert_ok(welcome)


def test_go_landmarks_labels_and_the_nether(museum, visitor):
    mark = museum.mark
    chat(visitor, "/go farm_2")                 # any merged warp name works
    wait_for(lambda: abs(where(museum)["x"] - 300.5) < 1, f"at the farm: {where(museum)}")
    time.sleep(2)
    m = museum.run("execute in minecraft:overworld if entity @e[type=text_display,tag=smp-season0-label,"
                   "x=290,y=60,z=-310,dx=30,dy=40,dz=20]", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    assert m.group(1) == "1", "one label for the merged farm landmark"
    chat_until(visitor, "/go netherhub", lambda: where(museum)["world"].endswith("nether"), f"in the nether: {where(museum)}")
    chat(visitor, "/go nope")
    wait_for(lambda: any(x["key"] == "season0-unknown" for x in museum.logs("SMPMSG", mark)), "unknown place message")
    chat(visitor, "/go")
    wait_for(lambda: where(museum)["world"] == "season0", "back at the old spawn")


def test_smp_commands_are_gone_here(museum, visitor):
    tree = set(museum.test("tree", NAME)["commands"])
    vanilla = {"?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w"}
    assert tree == vanilla | {"go"}, sorted(tree ^ (vanilla | {"go"}))   # no about/version/plugins/namespaced
    assert not tree & {"flair", "stats", "warp", "vault", "trade", "friend", "image"}, tree & {"flair", "stats", "warp", "vault", "trade", "image"}
    # hidden is not enough: without a permission plugin Bukkit lets everyone run these (they listed the plugins)
    from qol_fixtures import chat_lines
    n = len(visitor.console)
    for cmd in ("/plugins", "/version", "/bukkit:pl", "/about"):
        chat(visitor, cmd)
    visitor.page.wait_for_timeout(1500)
    lines = chat_lines(visitor, n)
    assert sum("Unknown or incomplete command" in l for l in lines) == 4 and not any("Plugins" in l or "Paper" in l for l in lines), lines
    mark = museum.mark
    chat_until(visitor, "/vault", lambda: any(x["key"] == "season0-not-here" for x in museum.logs("SMPMSG", mark)), "not-here message")


def test_missing_chunks_stay_empty(museum, visitor):
    museum.run(f"execute in minecraft:overworld run tp {NAME} 3000 100 3000")
    wait_for(lambda: abs(where(museum)["x"] - 3000.5) < 2, f"teleported far out: {where(museum)}")
    time.sleep(2)
    for y in (60, 64, 0, -40):
        assert museum.block(3000, y, 3000, world="season0")["type"].endswith("air")
    assert museum.block(160, 67, -176, world="season0")["type"] != "air", "the old spawn is real terrain"
    chat(visitor, "/go")


def test_last_years_imageframe_pictures_are_back_on_their_map_ids(museum, visitor):
    red = museum.test("state", "image-color", "255 0 0")["index"]
    m = museum.test("state", "image-map", 9)
    assert m["top"] == red and m["topCount"] > 128 * 128 * 0.6, m


def test_multi_map_pictures_use_each_maps_own_tile(museum, visitor):
    # ImageFrame stores one PNG per map (bigger than 128²): map 11 = the green tile, map 12 = the blue one (its stale
    # pixels from the first import replaced), not the top-left tile blown up across both
    for mapid, rgb in ((11, "0 255 0"), (12, "0 0 255")):
        want = museum.test("state", "image-color", rgb)["index"]
        m = museum.test("state", "image-map", mapid)
        assert m["top"] == want and m["topCount"] > 128 * 128 * 0.6, (mapid, m)


def test_last_years_animated_pictures_keep_their_frames(museum, visitor):
    a = museum.test("state", "image-anim", 10)
    assert a["frames"] == 2 and a["distinctFrames"] == 2 and a["delays"] == [100, 100], a


def test_nothing_is_written_back_across_a_restart(qol, museum, visitor):
    museum.run("execute in minecraft:overworld run setblock 160 120 -176 minecraft:gold_block")
    assert museum.block(160, 120, -176, world="season0")["type"] == "gold_block"
    qol.stack.procs["museum"].stop("stop", timeout=90)
    qol.stack.start_museum()
    from qol_fixtures import Console
    qol.stack.museum = Console(qol.stack.procs["museum"])
    museum = qol.stack.museum
    museum.run("forceload add 160 -176", expect=r"(?i)chunk|force")
    assert museum.block(160, 120, -176, world="season0")["type"].endswith("air"), "the museum saved a change"


# ---------------------------------------------------------------- newest tab wins (smp-return PreLogin)
# Velocity's kick-existing-players only works in online mode; smp-return replaces the old session instead, so a
# player in the SMP who opens Season 0 from Server Links (or refreshes) isn't refused with "already connected".

def _tab(qol, path):
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(MUSEUM_PLAYER[0])])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open(path)
    return ctx, g


def _velocity_since(qol, mark):
    return qol.stack.procs["velocity"].lines[mark:]


def test_newest_tab_wins_smp_then_season0_then_back(qol, museum, visitor):
    visitor.page.context.close()                    # the module's museum tab: start from nobody online
    time.sleep(2)
    vel = qol.stack.procs["velocity"]
    smp_ctx, smp = _tab(qol, "/game/")
    smp.wait_until(lambda: smp.in_world, "in the smp", 240000)
    assert qol.con.player(NAME)["world"], "the smp has the player"      # raises when they're not online
    mark = len(vel.lines)
    s0_ctx, s0 = _tab(qol, "/season0/")             # Server Links → season 0 (a new tab, same login)
    s0.wait_until(lambda: s0.in_world, "the new tab in season 0", 240000)
    assert where(museum)["gamemode"] == "SPECTATOR"
    smp.wait_until(lambda: not smp.in_world and "SmpScreen" in smp.screens[-3:], "the old smp tab replaced", 30000)
    lines = _velocity_since(qol, mark)
    assert any(f"{NAME} replaced by a new tab (-> season 0)" in l for l in lines), lines[-20:]
    assert not any("already connected" in l for l in lines), lines[-20:]
    n = len(smp.screens)
    s0.page.wait_for_timeout(8000)                  # the kicked tab waits for its player: no ping-pong
    assert s0.in_world and "ConnectScreen" not in smp.screens[n:], smp.screens[n:]
    assert int(museum.run("list", expect=r"There are (\d+) of a max").group(1)) == 1
    smp_ctx.close()

    mark = len(vel.lines)                           # and back: the smp in a new tab replaces the museum tab
    back_ctx, back = _tab(qol, "/game/")
    back.wait_until(lambda: back.in_world, "the new tab in the smp", 240000)
    s0.wait_until(lambda: not s0.in_world and "SmpScreen" in s0.screens[-3:], "the old museum tab replaced", 30000)
    assert any(f"{NAME} replaced by a new tab (-> smp)" in l for l in _velocity_since(qol, mark))
    s0_ctx.close()

    mark = len(vel.lines)                           # refresh straight away: rejoins, no "already connected"
    back.open("/game/")
    back.wait_until(lambda: back.in_world, "back in the smp after a refresh", 240000)
    assert not any("already connected" in l for l in _velocity_since(qol, mark))
    back_ctx.close()
