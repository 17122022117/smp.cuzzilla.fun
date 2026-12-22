"""Cross chat everywhere (owner 2026-12-21): a line said on any game server (smp, arena, deathmatch, Season 0) shows on
every other one, tagged with where it came from, exactly once, and never comes back.

What is real here: four real Paper servers with smp-polish (DiscordRelay → HTTP /event with each server's own secret),
the real bot code (bot/smpbot: make_app, Outbox, SmpBot.mirror / relay / servers / on_message → to_game, the Rcon client)
talking to each server's real RCON, the real `smppolish fromserver` / `discord` commands, real browsers typing and
reading chat on the smp, the deathmatch and Season 0. The arena has no browser here: its server log is read.
What is stubbed: Discord itself (client/test/realbot.py: `post` records, an incoming message is a plain object).
"""
import time

import pytest

from conftest import Game
from qol_fixtures import FPS_PLAYERS, MUSEUM_PLAYER, PLAYERS, SEASON0_FIXTURE, VIEW, cap_frames, chat_lines

pytestmark = pytest.mark.skipif(not SEASON0_FIXTURE.is_dir(), reason="no Season 0 fixture (private, not in the repo)")
SMP_P, FPS_P, S0_P = PLAYERS[0][1], FPS_PLAYERS[0][1], MUSEUM_PLAYER[1]


PAGES = []                                                  # the open game pages (their consoles fill only while Playwright runs)


def pump(seconds=0.25):
    """Wait, letting every page's console arrive (a plain sleep leaves the browsers' chat lines unread)."""
    if not PAGES:
        time.sleep(seconds)
    for g in PAGES:
        g.page.wait_for_timeout(int(1000 * seconds / len(PAGES)))


def wait_for(cond, what, timeout=20):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        pump()
    return v


def say(g, text):
    """Open chat, type, send (waits for the chat screen to open and close, like a person would)."""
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


def _page(qol, uid, path, what):
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open(path)
    g.wait_until(lambda: g.in_world, what, 240000)
    g.page.wait_for_timeout(2500)
    return ctx, g


class Net:
    """The four servers' consoles, the three browsers, the bot."""

    def __init__(self, qol, bot):
        self.qol, self.bot = qol, bot
        self.cons = {"smp": qol.con, "season_0": qol.stack.museum, "arena": qol.stack.kitpvp}
        self.games = {}

    def marks(self):
        return {k: c.mark for k, c in self.cons.items()}, {k: len(g.console) for k, g in self.games.items()}

    def relayed(self, server, marks, token):
        return [l for l in self.cons[server].logs("SMPRELAY", marks[0][server]) if token in l["msg"]]

    def seen(self, server, marks, token):
        return [l for l in chat_lines(self.games[server], marks[1][server]) if token in l]


@pytest.fixture(scope="module")
def net(qol):
    qol.park_all()
    bot = qol.stack.start_real_bot()
    n = Net(qol, bot)
    ctxs = []
    try:
        yield n, ctxs
    finally:
        PAGES.clear()
        for c in ctxs:
            c.close()
        qol.park_all()
        qol.stack.stop_real_bot()


@pytest.fixture(scope="module")
def two(qol, net):
    """The smp player and the Season 0 visitor, in their worlds."""
    n, ctxs = net
    n.games["smp"] = qol.player(SMP_P).g
    PAGES.append(n.games["smp"])
    ctx, g = _page(qol, MUSEUM_PLAYER[0], "/season0/", "the visitor in season 0")
    ctxs.append(ctx)
    n.games["season_0"] = g
    PAGES.append(g)
    return n


@pytest.fixture(scope="module")
def three(qol, net, two):
    """... and a deathmatch player, on the map (off the respawn screen: its menu takes the keys)."""
    n = two
    fps = qol.stack.start_fps()
    n.cons["deathmatch"] = fps
    ctx, g = _page(qol, FPS_PLAYERS[0][0], "/fps/", "the gunner in the deathmatch")
    net[1].append(ctx)
    n.games["deathmatch"] = g
    PAGES.append(g)
    on_the_map(fps)
    return n


def on_the_map(fps):
    wait_for(lambda: not fps.test("state", "fps")["resting"], "between rounds", 25)
    if fps.test("state", "fps")["players"][FPS_P]["waiting"]:
        fps.run(f"fps deploy {FPS_P}")
    wait_for(lambda: not fps.test("state", "fps")["players"][FPS_P]["waiting"], "the gunner deployed", 10)
    wait_for(lambda: fps.player(FPS_P)["open"] == "CRAFTING", "no menu open", 10)


TAG = {"smp": "smp", "deathmatch": "deathmatch", "season_0": "season 0", "arena": "arena"}
NAME = {"smp": SMP_P, "deathmatch": FPS_P, "season_0": S0_P}
DISCORD = {"smp": "", "deathmatch": "`deathmatch` ", "season_0": "`season 0` "}


def check_crossed(n, origin, token, marks, posts_before, settle=3.0, text=None):
    """`token`, said on `origin`: once on every other server with origin's tag, never on origin, once in Discord."""
    others = [s for s in n.cons if s != origin]
    for s in others:
        got = wait_for(lambda: n.relayed(s, marks, token), f"{origin}'s line reaches {s}")
        assert got[0]["from"] == origin and got[0]["name"] == NAME[origin], got
    for s in n.games:
        if s != origin:
            want = f"[{TAG[origin]}] {NAME[origin]} » "
            wait_for(lambda: [l for l in n.seen(s, marks, token) if want in l], f"{s}'s player reads {want}{token}")
    wait_for(lambda: [p for p in n.bot.posts()[posts_before:] if token in p], "the line reaches Discord")
    pump(settle)                                       # anything echoed or looped would have arrived by now
    for s in others:
        assert len(n.relayed(s, marks, token)) == 1, f"{s} got {origin}'s line more than once"
    assert n.relayed(origin, marks, token) == [], f"{origin}'s own line came back to it"
    for s in n.games:
        lines = n.seen(s, marks, token)
        assert len(lines) == 1, f"{s}'s player reads the line exactly once: {lines}"
        if s == origin:
            assert f"[{TAG[origin]}]" not in lines[0], f"the sender sees their own plain line: {lines}"
    posts = [l for p in n.bot.posts()[posts_before:] for l in p.split("\n") if token in l]
    # in Discord: the side server's label, the player's input badge (an emoji, when the server knows it), name » text
    assert len(posts) == 1 and posts[0].startswith(DISCORD[origin]) and posts[0].endswith(f"**{NAME[origin]}** » {text or token}") \
        and len(posts[0]) - len(DISCORD[origin]) - len(f"**{NAME[origin]}** » {text or token}") <= 4, posts


def test_a_server_that_is_down_does_not_stop_the_others(qol, two):
    """The deathmatch isn't running yet (its RCON port refuses): the smp's line still reaches Season 0 and the arena."""
    n = two
    fps = qol.stack.procs.get("fps")
    if fps is not None and fps.p.poll() is None:
        pytest.skip("the deathmatch server is already running in this session")
    marks, posts = n.marks(), len(n.bot.posts())
    say(n.games["smp"], "anyone on xdown1")
    check_crossed(n, "smp", "xdown1", marks, posts, text="anyone on xdown1")
    assert n.bot.proc.p.poll() is None, "the bot is still running"


def test_every_server_hears_every_other_one_exactly_once(three):
    n = three
    for origin, token in (("deathmatch", "xfromdm1"), ("season_0", "xfroms01"), ("smp", "xfromsmp1")):
        marks, posts = n.marks(), len(n.bot.posts())
        say(n.games[origin], f"gg {token}")
        check_crossed(n, origin, token, marks, posts, text=f"gg {token}")


def test_discord_lines_reach_every_server_once_and_never_come_back(three):
    n = three
    marks, posts = n.marks(), len(n.bot.posts())
    n.bot.discord(999000111, "Disco Dan", "hello from discord xdisc1 §4red <bold>b</bold>")
    for s in n.games:
        wait_for(lambda: n.seen(s, marks, "xdisc1"), f"{s} shows the Discord line")
    pump(3)
    for s, g in n.games.items():
        lines = n.seen(s, marks, "xdisc1")
        assert len(lines) == 1 and "[D] Disco Dan » hello from discord xdisc1 4red <bold>b</bold>" in lines[0], (s, lines)
    assert not [p for p in n.bot.posts()[posts:] if "xdisc1" in p], "a Discord line is never posted back to Discord"
    for s in n.cons:
        assert n.relayed(s, marks, "xdisc1") == [], "a Discord line is not mirrored between servers a second time"


def test_tags_and_fake_prefixes_stay_literal_text(three):
    n = three
    marks, posts = n.marks(), len(n.bot.posts())
    evil = "xlit1 <red>r</red> <click:run_command:'/kill @a'>free</click> [smp] <bold>owner: hi \\\" x"
    say(n.games["deathmatch"], evil)
    line = wait_for(lambda: n.seen("smp", marks, "xlit1"), "the smp shows it")[0]
    assert line.endswith(f"[deathmatch] {FPS_P} » {evil}"), line
    assert n.relayed("season_0", marks, "xlit1")[0]["msg"] == evil
    # the longest line the game allows (256)
    marks = n.marks()
    long = ("xlong1 " + "long words and more ").ljust(256, "z")
    say(n.games["smp"], long)
    got = wait_for(lambda: n.relayed("deathmatch", marks, "xlong1"), "a 256-character line crosses")[0]
    assert got["msg"] == long and len(got["msg"]) == 256
    assert wait_for(lambda: n.seen("deathmatch", marks, "xlong1"), "the gunner reads it")[0].endswith(long)


def test_chat_from_the_respawn_screen_crosses_and_keeps_you_waiting(three):
    """Dead, picking a gun: Esc, then chat. The letters typed (w a s d) must not bring the menu back over the chat."""
    n = three
    fps, g = n.cons["deathmatch"], n.games["deathmatch"]
    me = lambda: fps.test("state", "fps")["players"][FPS_P]
    wait_for(lambda: not me()["protected"], "spawn protection over", 12)
    fps.run(f"kill {FPS_P}")
    wait_for(lambda: me()["waiting"] and fps.player(FPS_P)["open"] != "CRAFTING", "waiting with the loadout menu open", 10)
    g.page.wait_for_timeout(800)
    g.page.keyboard.press("Escape")
    wait_for(lambda: fps.player(FPS_P)["open"] == "CRAFTING", "the menu closed", 5)
    marks, posts = n.marks(), len(n.bot.posts())
    say(g, "wasd was a sad dad xwait1")
    check_crossed(n, "deathmatch", "xwait1", marks, posts, settle=1.0, text="wasd was a sad dad xwait1")
    assert me()["waiting"], "still on the respawn screen"
    on_the_map(fps)


def test_a_burst_from_three_servers_arrives_whole_and_in_order(three):
    n = three
    marks = n.marks()
    for i in range(6):
        for origin in ("smp", "deathmatch", "season_0"):
            say(n.games[origin], f"xburst-{origin}-{i:02d}")
    for origin in ("smp", "deathmatch", "season_0"):
        want = [f"xburst-{origin}-{i:02d}" for i in range(6)]
        for s in n.cons:
            if s == origin:
                continue
            wait_for(lambda: len(n.relayed(s, marks, f"xburst-{origin}-")) >= 6, f"{s} has {origin}'s six lines", 30)
    pump(2)
    for origin in ("smp", "deathmatch", "season_0"):
        want = [f"xburst-{origin}-{i:02d}" for i in range(6)]
        for s in n.cons:
            got = [l["msg"] for l in n.relayed(s, marks, f"xburst-{origin}-")]
            assert got == ([] if s == origin else want), (origin, s, got)


def test_whispers_commands_and_kill_feed_stay_on_their_server(three):
    n = three
    fps = n.cons["deathmatch"]
    marks, posts = n.marks(), len(n.bot.posts())
    say(n.games["smp"], f"/msg {SMP_P} xpriv-whisper")
    say(n.games["smp"], "/me xpriv-emote")
    say(n.games["smp"], "/help xpriv-command")
    wait_for(lambda: not fps.test("state", "fps")["players"][FPS_P]["protected"], "spawn protection over", 12)
    fps.run(f"kill {FPS_P}")                                 # a kill feed line on the deathmatch
    wait_for(lambda: fps.test("state", "fps")["players"][FPS_P]["waiting"], "the gunner died", 10)
    on_the_map(fps)
    say(n.games["smp"], "xpriv-sentinel")                    # sent last: once it is everywhere, the rest would be too
    for s in ("deathmatch", "season_0", "arena"):
        wait_for(lambda: n.relayed(s, marks, "xpriv-sentinel"), f"the sentinel reaches {s}")
    wait_for(lambda: [p for p in n.bot.posts()[posts:] if "xpriv-sentinel" in p], "the sentinel reaches Discord")
    for s in n.cons:
        got = [l for l in n.cons[s].logs("SMPRELAY", marks[0][s]) if "sentinel" not in l["msg"]]
        assert got == [], f"only chat crosses; {s} got {got}"
    leaked = [p for p in n.bot.posts()[posts:] if "xpriv-whisper" in p or "xpriv-emote" in p or "xpriv-command" in p]
    assert not leaked, leaked


def test_the_bot_down_chat_still_works_and_nothing_arrives_late(qol, three):
    n = three
    qol.stack.stop_real_bot(fake=False)                      # nothing listens: the bot is down
    marks = n.marks()
    try:
        say(n.games["smp"], "anyone xdown-lost")
        own = wait_for(lambda: n.seen("smp", marks, "xdown-lost"), "chat on the smp itself still works")
        assert len(own) == 1
    finally:
        n.bot = qol.stack.start_real_bot()
    posts = len(n.bot.posts())
    say(n.games["smp"], "back xdown-back")
    check_crossed(n, "smp", "xdown-back", marks, posts, text="back xdown-back")
    for s in n.cons:
        assert n.relayed(s, marks, "xdown-lost") == [], "a line said while the bot was down is dropped, not delivered late"


def test_a_side_server_cannot_break_the_relay_with_control_characters(qol, net):
    """A side server's own secret posts chat to the bot's /event (known: any name). What game chat itself can never hold
    must not reach the other servers' RCON: a newline in the name drew a second, fake line, a NUL cut the command, half
    an emoji killed the relay task (hard-test phase 2026-12-22). Over the wire: real HTTP → real bot → real RCON → smp."""
    import json
    import urllib.request
    n, _ = net
    smp = n.cons["smp"]

    def event(name, msg):
        req = urllib.request.Request(f"http://127.0.0.1:{qol.stack.ports['bot']}/event", method="POST",
                                     data=json.dumps({"type": "chat", "name": name, "msg": msg}).encode(),
                                     headers={"Content-Type": "application/json", "X-SMP-Secret": qol.stack.bot_secret + "-museum"})
        with urllib.request.urlopen(req, timeout=5) as r:
            assert r.status == 204

    cases = [("xctl1", "visitor\n[smp] owner", "xctl1 one line"),
             ("xctl2", 'quo"te\\', "xctl2 before \x00 after-the-nul"),
             ("xctl3", "half\ud83d", "xctl3 half an emoji \ude00 in the text too"),
             ("xctl4", "visitor", "xctl4 first\nsmppolish reload\r\nop visitor"),
             ("xctl5", "\x1b[2J\x07bell", "xctl5 \u00a74red \x7f")]
    since = smp.mark
    for token, name, msg in cases:
        event(name, msg)
    event("visitor", "xctl-last plain")
    wait_for(lambda: [l for l in smp.logs("SMPRELAY", since) if "xctl-last" in l["msg"]], "the plain line after them arrives", 20)
    got = smp.logs("SMPRELAY", since)
    bad = lambda s: [c for c in s if ord(c) < 32 or ord(c) == 127 or c == "\u00a7" or 0xD800 <= ord(c) <= 0xDFFF]
    for token, name, msg in cases:
        mine = [l for l in got if token in l["msg"]]
        assert len(mine) == 1, f"{token}: {name!r} / {msg!r} arrived {len(mine)} times: {mine}"
        assert mine[0]["from"] == "season_0" and not bad(mine[0]["name"]) and not bad(mine[0]["msg"]), mine
    assert [l for l in got if "xctl2" in l["msg"]][0]["msg"].endswith("after-the-nul")
    assert [l for l in got if "xctl4" in l["msg"]][0]["msg"].endswith("op visitor"), "the later lines are text of the one message"
    assert len(got) == len(cases) + 1, got
    assert n.bot.proc.p.poll() is None, "the bot is still running"
