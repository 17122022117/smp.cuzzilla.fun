"""Hidden commands with every new feature on (hard-test phase, skeptic "sx"): a player with a modified client can type
anything. The owner's commands (/smppolish …, /gun, /fps), the test hooks (this stack has them ON, so `smppolish test`
exists for the console) and namespaced duplicates must answer a player exactly like a command that doesn't exist, and do
nothing. Also the deathmatch server's command tree, the one server that had no tree test. Since every server runs TAB +
PlaceholderAPI (owner 2026-12-23, the same tab menu everywhere), the same list is typed on all four servers (smp, the
deathmatch, the KitPvP arena, Season 0) and each one's command tree is pinned: TAB's /tab and PAPI's /papi included.
"""
import time

import pytest

from conftest import Game
from qol_fixtures import (FPS_PLAYERS, GROUND, KITPVP_FIXTURE, KITPVP_PLAYERS, MUSEUM_PLAYER, SEASON0_FIXTURE, VIEW,
                          Driver, cap_frames, chat_lines)

A = "smptester"
VANILLA = {"?", "help", "me", "msg", "teammsg", "tell", "tm", "trigger", "w"}
UNKNOWN = "Unknown or incomplete command"
HIDDEN = [
    "/smppolish", "/smppolish reload", "/smppolish lucky", "/smppolish mailboxes", "/smppolish loaders", "/smppolish tvs", "/smppolish tvs off",
    f'/smppolish fromserver smp "{A}" spoofed-by-a-player', f'/smppolish discord "{A}" spoofed-by-a-player',
    "/smppolish test echo x1", f"/smppolish test state x2 gun-give {A} ai_awp", "/smppolish drop now",
    f"/gun give ai_awp {A}", "/gun set ai_awp damage 999", "/gun dump", "/gun reload", "/fps round end", f"/fps deploy {A}",
    "/smp-polish:gun give ai_awp", "/smp-polish:smppolish reload", "/smppolish:gun give ai_awp", "/smppolish:smppolish reload",
    "/kitpvp setspawn", "/lucky", "/plugins", "/version", "/bukkit:plugins", "/paper", "/minecraft:give @s diamond",
    "/give @s diamond", "/op " + A, "/velocity version", "/server fps", "/lp", "/squaremap", "/papi version",
    "/pl", "/ver", "/about", "/icanhasbukkit", "/bukkit:version", "/bukkit:about", "/tps", "/mspt", "/reload", "/timings", "/spark",
    "/paper version", "/callback 00000000-0000-0000-0000-000000000000",
    # the tab list plugins, on every server now (TAB, PlaceholderAPI): hidden by smp-polish hide-commands
    "/tab", "/tab reload", "/tab debug", "/tab:tab", "/placeholderapi", "/papi parse me %player_name%",
    "/placeholderapi:papi", "/placeholderapi:placeholderapi reload",
    # the plot server's own (docs/PLOTWORLD-PLAN.md): nowhere else, and WorldEdit's not at all
    "/plot", "/plot home", "//set stone", "//wand", "//copy", "/brush sphere stone 3", "/we", "/worldedit", "/fawe", "/build save x",
]


def run_hidden(d, con, name):
    """Types every hidden command; returns (chat lines since, server log lines since)."""
    n, mark = len(d.g.console), con.mark
    for cmd in HIDDEN:
        d.chat(cmd)
    d.page.wait_for_timeout(1500)
    return chat_lines(d.g, n), con.proc.lines[mark:]


def check(lines, log, name, con):
    unknown = sum(UNKNOWN in l for l in lines)
    # (lines of an earlier test can still arrive: an advancement, a game mode change. No hidden command says those.)
    odd = [l for l in lines if UNKNOWN not in l and "<--[HERE]" not in l and not any(c.lstrip("/") in l for c in HIDDEN)
           and "has made the advancement" not in l and "Your game mode has been updated" not in l]
    assert unknown == len(HIDDEN), f"{unknown} of {len(HIDDEN)} answered like an unknown command; other lines: {odd}"
    assert not odd, f"something answered a player: {odd}"
    ran = [l for l in log if any(k in l for k in ("SMPRELAY", "SMPTEST", "reloaded", "spoofed-by-a-player", "Made " + name))
           and "issued server command" not in l]
    assert not ran, ran
    inv = con.inv(name)["slots"]
    assert not any(v["type"] in ("diamond", "carrot_on_a_stick") for v in inv.values()) or name != A, inv


def test_hidden_commands_answer_a_player_like_unknown_ones(qol):
    d = qol.player(A)
    d.close_any_screen()
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"tp {A} 700.5 {GROUND} 0.5")
    lines, log = run_hidden(d, qol.con, A)
    check(lines, log, A, qol.con)
    tree = set(qol.con.test("tree", A)["commands"])
    assert tree == VANILLA | {"flair", "stats", "warp", "vault", "trade", "friend", "shops", "image"}, sorted(tree)


@pytest.fixture
def gunner(qol):
    fps = qol.stack.start_fps()
    qol.park_all()
    uid, name = FPS_PLAYERS[0]
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    try:
        g = Game(ctx.new_page(), qol.stack.base)
        g.open("/fps/")
        g.wait_until(lambda: g.in_world, f"{name} in the deathmatch", 240000)
        g.page.wait_for_timeout(2500)
        yield Driver(g, name, fps), fps, name
    finally:
        ctx.close()
        time.sleep(1.5)


def test_the_deathmatch_server_shows_only_vanilla_commands_and_hides_the_rest(gunner):
    d, fps, name = gunner
    tree = set(fps.test("tree", name)["commands"])
    assert tree == VANILLA, sorted(tree ^ VANILLA)
    fps.run(f"fps deploy {name}")
    d.page.wait_for_timeout(1500)
    d.close_any_screen()
    lines, log = run_hidden(d, fps, name)
    check(lines, log, name, fps)


def side_player(qol, uid, name, path, con):
    """A real browser on a side server's page (its page guard connects to that server)."""
    qol.park_all()
    for attempt in (1, 2):
        ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open(path)
        try:
            g.wait_until(lambda: g.in_world, f"{name} on {path}", 240000)
            g.page.wait_for_timeout(2500)
            return ctx, Driver(g, name, con)
        except AssertionError:
            ctx.close()
            if attempt == 2:
                raise


@pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
def test_the_kitpvp_arena_shows_only_vanilla_commands_and_its_own_and_hides_the_rest(qol):
    uid, name = KITPVP_PLAYERS[1]
    con = qol.stack.kitpvp
    ctx, d = side_player(qol, uid, name, "/kitpvp/", con)
    try:
        tree = set(con.test("tree", name)["commands"])
        assert tree == VANILLA | {"kit", "spawn"}, sorted(tree ^ (VANILLA | {"kit", "spawn"}))
        lines, log = run_hidden(d, con, name)
        check(lines, log, name, con)
    finally:
        ctx.close()
        time.sleep(1.5)


@pytest.mark.skipif(not SEASON0_FIXTURE.is_dir(), reason="no Season 0 fixture (private, not in the repo)")
def test_season_zero_shows_only_vanilla_commands_and_go_and_hides_the_rest(qol):
    uid, name = MUSEUM_PLAYER
    con = qol.stack.museum
    ctx, d = side_player(qol, uid, name, "/season0/", con)
    try:
        tree = set(con.test("tree", name)["commands"])
        assert tree == VANILLA | {"go"}, sorted(tree ^ (VANILLA | {"go"}))
        lines, log = run_hidden(d, con, name)
        check(lines, log, name, con)
    finally:
        ctx.close()
        time.sleep(1.5)
