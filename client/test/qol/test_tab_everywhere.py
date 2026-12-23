"""The same tab menu on every server (owner 2026-12-23): TAB + PlaceholderAPI with ONE shared config on the smp, the
KitPvP arena, the deathmatch and Season 0. Each shows the shared header and ping column, its own numbers (smp: day,
☠ deaths ⏱ playtime; kitpvp: kills, K/D, best streak; deathmatch: time left, your score, the leader; Season 0: last
year's world + visitors so far) and a network line with the counts per server from Velocity (smp-return, channel
smp:network), which follows a player hopping servers.

What each client is SENT is read off the wire on the server (smp-polish TabTap, test mode only: `smppolish test tab`),
and a screenshot of the open tab menu is taken on every server (client/test/<stack>/shots/tab-*.png).
"""
import re
import time

import pytest

from conftest import Game
from qol_fixtures import (FPS_PLAYERS, KITPVP_FIXTURE, KITPVP_PLAYERS, MUSEUM_PLAYER, SEASON0_FIXTURE, VIEW, Driver,
                          cap_frames)

A, B = "smptester", "smpalt"
FIGHTER = KITPVP_PLAYERS[0][1]
GUNNER = FPS_PLAYERS[0][1]
VISITOR = MUSEUM_PLAYER[1]
WORDMARK = "S M P . C U Z Z I L L A . F U N"


def wait_for(cond, what, timeout=20):
    deadline = time.time() + timeout
    last = None
    while True:
        last = cond()
        if last:
            return last
        assert time.time() < deadline, f"{what}: {last!r}"
        time.sleep(0.4)


def tab(con, name) -> dict:
    t = con.test("tab", name)
    assert "tap not installed" not in str(t.get("error", "")), t
    return t


def network(t: dict) -> dict[str, int] | None:
    """The footer's network line as {label: count}, with "total"."""
    m = re.search(r"(\d+) online: (.+)", t["footer"])
    if not m:
        return None
    out = {"total": int(m.group(1))}
    for part in m.group(2).split("  ·  "):
        n, label = part.strip().split(" ", 1)
        out[label] = int(n)
    return out


def wait_network(con, name, want: dict, timeout=12):
    """Until the viewer's network line has exactly `want` (labels left out = nobody there)."""
    return wait_for(lambda: (lambda n: n if n == want else None)(network(tab(con, name))),
                    f"{name}'s network line to be {want} (footer: {tab(con, name)['footer']!r})", timeout)


def shared_look(t: dict):
    assert WORDMARK in t["header"], t["header"]
    assert re.search(r"·  \d+ms", t["footer"]), t["footer"]                 # the ping on every server
    assert t["slots"].get("LIST"), f"no ping column: {t['slots']}"


def screenshot_tab(g, name: str, shots) -> str:
    """Hold Tab in the game and keep a picture of the open tab menu. The first-visit toasts (new recipes, the Social
    Interactions and movement tutorials) sit over the right edge: the recipe ones time out, the tutorials go once their
    screen (P) was opened and the player walked, jumped and looked around (like gun_sheets.past_tutorial)."""
    page = g.page
    page.mouse.click(VIEW[0] // 2, VIEW[1] // 2)                             # focus the game (no screen open)
    page.wait_for_timeout(300)
    n = len(g.screens)
    page.keyboard.press("p")
    deadline = time.time() + 4
    while time.time() < deadline and "SocialInteractionsScreen" not in g.screens[n:]:
        page.wait_for_timeout(100)
    if "SocialInteractionsScreen" in g.screens[n:]:
        page.keyboard.press("Escape")
    page.wait_for_timeout(300)
    page.mouse.click(VIEW[0] // 2, VIEW[1] // 2)
    page.keyboard.down("w")                                                  # past the "Move with WASD" tutorial
    for i in range(6):
        page.keyboard.press("Space")
        page.wait_for_timeout(550)
    page.keyboard.up("w")
    for i in range(48):                                                      # ... and "Look around" (its bar fills slowly)
        page.mouse.move(VIEW[0] // 2 + (400 if i % 2 else -400), VIEW[1] // 2, steps=4)
        page.wait_for_timeout(80)
    page.wait_for_timeout(5500)
    page.keyboard.down("Tab")
    try:
        page.wait_for_timeout(900)
        p = shots / f"tab-{name}.png"
        page.screenshot(path=str(p))
    finally:
        page.keyboard.up("Tab")
    return str(p)


@pytest.fixture(scope="module")
def shots():
    import stack as stack_mod
    d = stack_mod.STACK / "shots"
    d.mkdir(exist_ok=True)
    return d


@pytest.fixture(scope="module")
def me(qol):
    qol.park_all()                         # nobody else on the smp: exact counts
    d = qol.player(A)
    d.close_any_screen()
    return d


def side_page(qol, uid, path, what):
    for attempt in (1, 2):                 # software-rendered clients sometimes stall while booting next to others
        ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
        ctx.add_cookies([qol.stack.cookie(uid)])
        pre = ctx.new_page()                   # a returning player: the tutorial toasts were done long ago
        pre.goto(qol.stack.base + "/")
        pre.evaluate("() => localStorage.setItem('mc:/options.txt', 'version:5023\\ntutorialStep:none\\n')")
        pre.close()
        g = Game(ctx.new_page(), qol.stack.base)
        g.open(path)
        try:
            g.wait_until(lambda: g.in_world, what, 240000)
            g.page.wait_for_timeout(2000)
            return ctx, g
        except AssertionError:
            ctx.close()
            if attempt == 2:
                raise


def test_the_smp_tab_keeps_the_season_stats_and_shows_the_network(qol, me, shots):
    con = qol.con
    t = wait_for(lambda: (lambda t: t if network(t) else None)(tab(con, A)), "the smp tab with a network line")
    shared_look(t)
    assert "~" in t["header"], "the brand line under the wordmark"
    assert re.search(r"DAY \d+ / \d+  ·  \d+ms", t["footer"]), t["footer"]       # the season day stays on the smp
    wait_network(con, A, {"total": 1, "smp": 1})
    row = t["list"][A]
    assert re.search(rf"{A}  ☠ \d+  ⏱ \S+", row), row                       # deaths + playtime after the name
    assert t["below"].get(A, "").startswith("☠ "), t["below"]               # deaths under the name tag
    state = con.test("state", "tab-lines")
    assert state["server"] == "smp" and state["counts"].get("smp") == 1, state
    print("screenshot:", screenshot_tab(me.g, "smp", shots))


@pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
def test_kitpvp_shows_its_own_numbers_and_the_smp_sees_it_in_the_network_line(qol, me, shots):
    arena = qol.stack.kitpvp
    ctx, g = side_page(qol, KITPVP_PLAYERS[0][0], "/kitpvp/", f"{FIGHTER} in the arena")
    try:
        want = {"total": 2, "smp": 1, "kitpvp": 1}
        wait_network(arena, FIGHTER, want)
        wait_network(qol.con, A, want)                                       # the smp hears about the arena
        t = tab(arena, FIGHTER)
        shared_look(t)
        assert re.search(r"⚔ kitpvp  ·  \d+ kills?  ·  K/D \d+\.\d\d  ·  best streak \d+  ·  \d+ms", t["footer"]), t["footer"]
        assert "DAY " not in t["footer"] and "⏱" not in str(t["list"]), "season stats stay on the smp"
        assert re.search(rf"{FIGHTER}  ⚔ \d+  ☠ \d+", t["list"][FIGHTER]), t["list"]
        assert wait_for(lambda: tab(arena, FIGHTER)["below"].get(FIGHTER, "").startswith("⚔ "), "kills under the name"), t
        # the numbers are the arena's own lifetime record of this player
        r = arena.test("state", "kitpvp")["players"][FIGHTER]
        m = re.search(r"(\d+) kills?  ·  K/D (\S+)  ·  best streak (\d+)", t["footer"])
        assert (int(m.group(1)), int(m.group(3))) == (r["kills"], r["best"]), (t["footer"], r)
        assert m.group(2) == f"{r['kills'] / max(1, r['deaths']):.2f}", (t["footer"], r)
        assert t["list"][FIGHTER].endswith(f"⚔ {r['kills']}  ☠ {r['deaths']}"), (t["list"], r)
        assert arena.test("state", "tab-lines")["server"] == "kitpvp"
        print("screenshot:", screenshot_tab(g, "kitpvp", shots))
        print("screenshot:", screenshot_tab(me.g, "smp-with-kitpvp", shots))
    finally:
        ctx.close()
    wait_network(qol.con, A, {"total": 1, "smp": 1})                         # gone again within seconds


def test_the_deathmatch_shows_time_left_your_score_and_the_leader(qol, me, shots):
    fps = qol.stack.start_fps()
    ctx, g = side_page(qol, FPS_PLAYERS[0][0], "/fps/", f"{GUNNER} in the deathmatch")
    try:
        fps.run(f"fps deploy {GUNNER}")
        want = {"total": 2, "smp": 1, "deathmatch": 1}
        wait_network(fps, GUNNER, want)
        wait_network(qol.con, A, want)
        t = tab(fps, GUNNER)
        shared_look(t)
        m = re.search(r"deathmatch  ·  (\d+):(\d\d) left  ·  you (\d+)  ·  (leader nobody yet|you lead|leader \S+ \d+)  ·  \d+ms",
                      t["footer"])
        assert m, t["footer"]
        first = int(m.group(1)) * 60 + int(m.group(2))
        time.sleep(2.5)                                                       # the round clock runs in the tab
        m2 = re.search(r"(\d+):(\d\d) left", tab(fps, GUNNER)["footer"])
        assert int(m2.group(1)) * 60 + int(m2.group(2)) < first, (t["footer"], tab(fps, GUNNER)["footer"])
        assert re.search(rf"{GUNNER}  ⚔ \d+  ☠ \d+", t["list"][GUNNER]), t["list"]
        r = fps.test("state", "fps")["players"][GUNNER]                     # this round's numbers
        assert t["list"][GUNNER].endswith(f"⚔ {r['kills']}  ☠ {r['deaths']}"), (t["list"], r)
        assert int(m.group(3)) == r["kills"], (t["footer"], r)
        assert t["below"].get(GUNNER, "").startswith("⚔ "), t["below"]
        print("screenshot:", screenshot_tab(g, "deathmatch", shots))
    finally:
        ctx.close()
    wait_network(qol.con, A, {"total": 1, "smp": 1})


@pytest.mark.skipif(not SEASON0_FIXTURE.is_dir(), reason="no Season 0 fixture (private, not in the repo)")
def test_season_zero_shows_last_years_world_and_its_visitors(qol, me, shots):
    museum = qol.stack.museum
    ctx, g = side_page(qol, MUSEUM_PLAYER[0], "/season0/", f"{VISITOR} in season 0")
    at = museum.player(VISITOR)                                              # the screenshot walks: put them back after
    try:
        want = {"total": 2, "smp": 1, "season 0": 1}
        wait_network(museum, VISITOR, want)
        wait_network(qol.con, A, want)
        t = tab(museum, VISITOR)
        shared_look(t)
        assert re.search(r"season 0  ·  last year's world  ·  [1-9]\d* visitors? so far  ·  \d+ms", t["footer"]), t["footer"]
        assert "BELOW_NAME" not in t["slots"], f"nothing under name tags on season 0: {t['slots']}"
        assert "☠" not in t["list"][VISITOR] and "⏱" not in t["list"][VISITOR], t["list"]
        print("screenshot:", screenshot_tab(g, "season0", shots))
    finally:
        museum.run(f"tp {VISITOR} {at['x']} {at['y']} {at['z']} {at['yaw']} {at['pitch']}")
        time.sleep(0.5)
        ctx.close()
    wait_network(qol.con, A, {"total": 1, "smp": 1})


@pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
def test_the_network_line_follows_a_player_hopping_servers(qol, me):
    """smpalt plays on the smp, then opens the arena (newest tab wins: the smp session ends): every server's line moves
    the count from smp to kitpvp within seconds, and back when they leave the arena."""
    qol.player(B)
    wait_network(qol.con, A, {"total": 2, "smp": 2})
    uid = next(u for u, n in __import__("qol_fixtures").PLAYERS if n == B)
    ctx, g = side_page(qol, uid, "/kitpvp/", f"{B} hopped to the arena")
    try:
        t0 = time.time()
        wait_network(qol.con, A, {"total": 2, "smp": 1, "kitpvp": 1})
        wait_network(qol.stack.kitpvp, B, {"total": 2, "smp": 1, "kitpvp": 1})
        assert time.time() - t0 < 10
        # the arena line draws its own server in the glow colour, the smp's draws smp: checked in NetworkLineTest
    finally:
        ctx.close()
        qol.forget(B)                                                         # its old smp page was replaced
    wait_network(qol.con, A, {"total": 1, "smp": 1})
