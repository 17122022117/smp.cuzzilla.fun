"""Server polish (smp-polish + TAB + PlaceholderAPI) seen from the real browser client on the local stack.

The stack loads a test-only private config (stack.TEST_PRIVATE): season started 2 days ago, test milestone lines,
deaths step 1, blocklist [badword]. Slow (boots real servers). Skip with SMP_SKIP_SERVER=1.
"""
import os
import re
import time

import pytest

from conftest import SITE, Game

pytestmark = pytest.mark.skipif(os.environ.get("SMP_SKIP_SERVER") == "1", reason="SMP_SKIP_SERVER=1")


@pytest.fixture(scope="module")
def stack():
    import stack as stack_mod
    s = stack_mod.Stack(SITE)
    s.start()
    yield s
    s.stop()


@pytest.fixture(scope="module")
def player(browser, stack):
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    ctx.add_cookies([stack.cookie()])
    g = Game(ctx.new_page(), stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, "being in the world")
    g.page.wait_for_timeout(3000)
    yield g
    ctx.close()


def chat(g, text):
    g.page.keyboard.press("t")
    g.page.wait_for_timeout(600)
    g.page.keyboard.type(text)
    g.page.wait_for_timeout(200)
    g.page.keyboard.press("Enter")
    g.page.wait_for_timeout(400)


def saw(g, needle, since, timeout_ms=15000):
    """The client printed a chat line containing needle (the client logs every received line as '[CHAT] ...')."""
    g.wait_until(lambda: any("[CHAT]" in c and needle in c for c in g.console[since:]), f"chat line {needle!r}", timeout_ms)


def chat_lines(g, since):
    return [c.split("[CHAT] ", 1)[1] for c in g.console[since:] if "[CHAT] " in c]


def test_chat_line_has_brand_prefix(player):
    n = len(player.console)
    chat(player, "hello from the test")
    saw(player, "[SMP] [unknown player head] smptester » hello from the test", n)   # the head: ChatFormat chat.heads


def test_discord_bridge_both_ways(player, stack):
    """Game chat reaches the bot's /event endpoint; the bot's RCON relay command shows a branded, literal line."""
    chat(player, "bridge check <red>x")
    deadline = time.time() + 10
    while time.time() < deadline and not any(e.get("msg") == "bridge check <red>x" for e in stack.bot_events):
        time.sleep(0.2)
    assert {"type": "chat", "name": "smptester", "msg": "bridge check <red>x"} in stack.bot_events  # no flair set
    chat(player, "/flair bridged")
    chat(player, "flair check")
    deadline = time.time() + 10
    while time.time() < deadline and not any(e.get("msg") == "flair check" for e in stack.bot_events):
        time.sleep(0.2)
    assert {"type": "chat", "name": "smptester", "flair": "bridged", "msg": "flair check"} in stack.bot_events
    chat(player, "/flair clear")
    n = len(player.console)
    stack.procs["paper"].send('smppolish discord "disco guy" <bold>hey</bold> @everyone')
    saw(player, "[SMP] [D] disco guy » <bold>hey</bold> @everyone", n)
    # the other server's chat (bot relay, smp <-> arena, owner 2026-12-14): tagged, unparsed, unknown servers refused
    stack.procs["paper"].send('smppolish fromserver arena "arena guy" <bold>gg</bold>')
    saw(player, "[SMP] [arena] arena guy » <bold>gg</bold>", n)


def test_flair_is_validated_and_shows_in_chat(player):
    n = len(player.console)
    chat(player, "/flair Admin")
    saw(player, "That flair is reserved.", n)
    chat(player, "/flair b4d w0rd")
    saw(player, "Not that one.", n)
    chat(player, "/flair <red>x")
    saw(player, "Only letters", n)
    chat(player, "/flair the menace")
    saw(player, "Looks like: [SMP] ✦the menace✦ [unknown player head] smptester » hello", n)
    chat(player, "flair on")
    saw(player, "[SMP] ✦the menace✦ [unknown player head] smptester » flair on", n)
    chat(player, "/flair clear")
    saw(player, "Flair removed.", n)
    m = len(player.console)
    chat(player, "flair off")
    saw(player, "[SMP] [unknown player head] smptester » flair off", m)


def test_stats_command(player):
    n = len(player.console)
    chat(player, "/stats")
    saw(player, "smptester  ☠ ", n)
    line = next(l for l in chat_lines(player, n) if "smptester  ☠ " in l)
    assert "⏱ " in line and "joined day 3" in line, line
    chat(player, "/stats nobody_here")
    saw(player, "Nobody called nobody_here has played here.", n)


def test_tab_and_papi_commands_are_invisible_to_players(player, stack):
    paper = stack.procs["paper"]
    assert any("[SmpPolish] hid /tab from players" in l for l in paper.lines)
    assert any("[SmpPolish] hid /placeholderapi from players" in l for l in paper.lines)
    n, mark = len(player.console), len(paper.lines)
    for cmd in ("/tab", "/tab reload", "/papi", "/placeholderapi version", "/smppolish reload"):
        chat(player, cmd)
    saw(player, "Unknown or incomplete command", n)  # exactly what a nonexistent command gets
    player.page.wait_for_timeout(1500)
    leaked = [l for l in chat_lines(player, n) if any(k in l for k in ("TAB v", "NEZNAMY", "PlaceholderAPI", "reloaded"))]
    assert not leaked, leaked
    # Paper logs every attempt ("issued server command"); what matters is that nothing ran
    after = paper.lines[mark:]
    ran = [l for l in after if "private config" in l or "[TAB]" in l or "[PlaceholderAPI]" in l or "SmpPolish] reloaded" in l]
    assert not ran, ran


def test_help_index_and_proxy_commands_for_players(player):
    """/help shows our short index (smp/config/help.yml), not Bukkit's plugin list; Velocity's /server and /velocity are
    console-only (smp-return denies velocity.command.* to players)."""
    n = len(player.console)
    chat(player, "/help")
    saw(player, "Commands you have:", n)
    player.page.wait_for_timeout(800)
    lines = chat_lines(player, n)
    assert any(l.startswith("/stats") for l in lines), lines
    assert not any("Bukkit:" in l or "/version" in l or "/plugins" in l for l in lines), lines
    n = len(player.console)
    chat(player, "/help Features")
    saw(player, "/help survival", n)
    n = len(player.console)
    chat(player, "/help survival")
    saw(player, "graves keep your things", n)
    n = len(player.console)
    for cmd in ("/server", "/server limbo", "/velocity version"):
        chat(player, cmd)
    player.page.wait_for_timeout(1500)
    lines = chat_lines(player, n)
    assert sum("Unknown or incomplete command" in l for l in lines) == 3, lines
    assert not any("Available servers" in l or "Velocity" in l or "SIGNAL LOST" in l for l in lines), lines


def test_tab_placeholders_resolve(stack):
    """What TAB shows in the tab list / under name tags, resolved through PlaceholderAPI exactly as TAB does."""
    paper = stack.procs["paper"]
    for ph, pattern in (("%smppolish_day%", r"INFO\]: DAY 3 / 14\s*$"),
                        ("%smppolish_deaths%", r"INFO\]: \d+\s*$"),
                        ("%smppolish_playtime%", r"INFO\]: \d+(h\d\d)?m\s*$")):
        mark = len(paper.lines)
        paper.send(f"papi parse smptester {ph}")
        deadline = time.time() + 15
        while not any(re.search(pattern, l) for l in paper.lines[mark:]):
            assert time.time() < deadline, f"{ph}: {paper.lines[mark:]}"
            time.sleep(0.25)


def test_server_links_are_the_map_season0_then_the_repo(player, stack):
    """Pause → Server Links… → the first link (the map) → vanilla confirm → new tab (window.open stubbed: no network).
    The two links (map, then GitHub repo) are the client's only links (docs/BRANDING.md)."""
    paper = stack.procs["paper"]
    assert any("server link: smp.cuzzilla.fun map -> https://play.smp.cuzzilla.fun:8443/map/" in l for l in paper.lines)
    assert any("server link: season 0 map -> https://play.smp.cuzzilla.fun:8443/season0-map/" in l for l in paper.lines)
    assert any("server link: smp.cuzzilla.fun on GitHub -> https://github.com/17122022117/smp.cuzzilla.fun" in l for l in paper.lines)
    g = player
    # the real new tab is caught (webcraft's auth vault makes window.open unwritable, so it can't be stubbed); it never
    # reaches the network
    ctx = g.page.context
    ctx.route("https://play.smp.cuzzilla.fun:8443/**", lambda r: r.fulfill(status=200, body="<title>map</title>"))
    tabs = []
    ctx.on("page", lambda t: tabs.append(t))
    g.page.keyboard.press("Escape")
    g.wait_screen(lambda s: s == "PauseScreen", 15000)
    n = len(g.screens)
    # pause menu: Back, Advancements, Statistics, Server Links…, Options, World Options, Disconnect (Shift+Tab from the end)
    for _ in range(4):
        g.page.keyboard.press("Shift+Tab")
        g.page.wait_for_timeout(150)
    g.page.keyboard.press("Enter")
    g.wait_until(lambda: len(g.screens) > n and g.screens[-1] not in ("PauseScreen", "-"), "the server links dialog", 15000)
    g.page.wait_for_timeout(500)
    g.page.keyboard.press("Tab")          # first link in the dialog
    g.page.keyboard.press("Enter")
    g.wait_screen(lambda s: s == "ConfirmLinkScreen", 15000)
    g.page.wait_for_timeout(500)
    g.page.keyboard.press("Enter")        # "Open" has the initial focus (Tab would move to "Copy to Clipboard")
    g.wait_until(lambda: len(tabs) > 0, "the link's new tab", 10000)
    tabs[0].wait_for_load_state()
    assert [t.url for t in tabs] == ["https://play.smp.cuzzilla.fun:8443/map/"], [t.url for t in tabs]
    # the new tab must not get a handle on the game tab (noopener, or opener nulled right after; nginx's
    # Referrer-Policy same-origin keeps the referrer in either case)
    assert tabs[0].evaluate("window.opener") is None
    tabs[0].close()
    # on the live site those pages share the game's origin: one of ours still opens (only /game/ itself may not)
    n = len(tabs)
    g.js("() => window.__smpOpen(location.origin + '/stats')")
    g.wait_until(lambda: len(tabs) > n, "a same-origin page of ours opening", 10000)
    assert tabs[-1].url.endswith("/stats"), tabs[-1].url
    tabs[-1].close()
    g.page.keyboard.press("Escape")
    g.page.wait_for_timeout(500)
    for _ in range(3):
        if g.screens[-1] == "-":
            break
        g.page.keyboard.press("Escape")
        g.page.wait_for_timeout(500)


def test_first_death_and_death_milestone_broadcast(player, stack):
    # runs last: it leaves the player on the death screen
    n = len(player.console)
    stack.procs["paper"].send("kill smptester")
    saw(player, "TESTFIRST smptester died first", n)
    saw(player, "TESTMILESTONE smptester died 1", n)


def test_test_hooks_do_not_exist_without_the_env_var(stack):
    """smp-polish's e2e hooks (TestHooks) are only built with SMP_POLISH_TEST=1; this stack runs like production."""
    paper = stack.procs["paper"]
    mark = len(paper.lines)
    paper.send("smppolish test echo prodcheck")
    deadline = time.time() + 10
    # `smppolish` exists, so the console answers "Incorrect argument" (unknown subcommand) rather than "Unknown command"
    while not any("Unknown or incomplete command" in l or "Incorrect argument for command" in l for l in paper.lines[mark:]):
        assert time.time() < deadline, paper.lines[mark:]
        time.sleep(0.2)
    assert not any("SMPTEST" in l or "TEST HOOKS ACTIVE" in l for l in paper.lines), "test hooks active in a production-like stack"
