import asyncio
import json
import sqlite3
import struct

import pytest
from aiohttp.test_utils import TestClient, TestServer

from smpbot import names, text, voice
from smpbot.events import Outbox, make_app
from smpbot.rcon import Rcon, RconError, packet
from smpbot.reveals import RevealTracker

SECRET = "s" * 40


def run(coro):
    return asyncio.run(coro)


# ---- transmissions -------------------------------------------------------------------------------------------
def state(key, archive=0):
    return {"current": {"key": key, "name": "SECRET-NAME"} if key else None, "archive": [{}] * archive}


def test_first_run_seeds_silently_then_announces_new_keys_once(tmp_path):
    p = str(tmp_path / "bot.json")
    t = RevealTracker(p)
    assert t.update(state("a")) is None            # existing reveal at first start: not re-posted
    assert t.update(state("a")) is None
    assert t.update(state("b", 1)) == 2
    assert t.update(state("b", 1)) == 2, "not posted yet (no done()): still due"
    t.done()
    assert t.update(state("b", 1)) is None
    assert RevealTracker(p).update(state("b", 1)) is None   # restart: no repost
    assert RevealTracker(p).update(state("d", 3)) == 4      # missed "c" while down: only the newest


def test_first_run_before_any_reveal(tmp_path):
    t = RevealTracker(str(tmp_path / "bot.json"))
    assert t.update(state(None)) is None
    assert t.update(state("a")) == 1


def test_transmission_post_never_names_anyone():
    msg = voice.transmission(4, "https://smp.cuzzilla.fun")
    assert "TRANSMISSION 04" in msg and "https://smp.cuzzilla.fun" in msg
    assert "SECRET" not in msg and "@" not in msg


# ---- status ---------------------------------------------------------------------------------------------------
def test_status_countdown_and_phase():
    day = 86_400_000
    lines = voice.status_lines({"target": 10 * day + 5, "finale": False}, 0, True)
    assert lines[0] == "T-11" and any("signal test" in l for l in lines)
    assert all(len(l) <= 128 for l in lines)
    assert "▚ signal acquired" in voice.status_lines({"target": 0, "finale": True}, 5, False)
    assert voice.status_lines(None, 0, False)  # site down: still has lines


# ---- game -> Discord -------------------------------------------------------------------------------------------
def test_chat_line_escapes_markdown_and_mentions():
    s = voice.chat_line("cool_guy", "@everyone **bold** [x](http://e.vil) `code` <@123>")
    assert "@everyone" not in s and "<@123>" not in s
    assert "\\*\\*bold\\*\\*" in s and "cool\\_guy" in s and "\\[x\\]\\(" in s
    assert voice.chat_line("a", "- list").endswith("\\- list")
    assert voice.chat_line("smptester", "hi", "the_menace @here") == "✦the\\_menace @​here✦ **smptester** » hi"
    assert voice.chat_line("smptester", "hi", "  ") == "**smptester** » hi"


def test_chat_line_shows_the_input_badge_as_an_emoji():
    assert voice.chat_line("bob", "gg", None, "pad") == "🎮 **bob** » gg"
    assert voice.chat_line("carol", "lol", "menace", "touch") == "✦menace✦ 📱 **carol** » lol"
    assert voice.chat_line("alice", "hi", None, "kbm") == "⌨️ **alice** » hi"
    assert voice.chat_line("eve", "hi", None, "<@123>") == "**eve** » hi"          # only known modes
    assert voice.chat_line("a", "-# small").endswith("\\-\\# small")


def test_recap():
    [r] = voice.recap(3, 14, ["a_b died 4 times", ""])
    assert r.startswith("▚ **DAY 3 / 14** ▚") and "a\\_b died 4 times" in r
    assert "a quiet day" in voice.recap(2, 14, [])[0]


def test_recap_headers_at_the_end_and_long_recaps_are_split():
    assert voice.recap(30, 30, ["over"], final=True)[0].startswith("▚▚ **SEASON OVER** ▚▚")
    assert voice.recap(31, 30, ["x"])[0].startswith("▚ **THE LAST HOURS** ▚"), "not a second DAY 30 / 30"
    msgs = voice.recap(3, 30, ["_" * 300] * 10)          # escaping doubles every line: 6000+ characters
    assert len(msgs) > 1 and all(len(m) <= 2000 for m in msgs)
    assert msgs[0].startswith("▚ **DAY 3 / 30** ▚") and msgs[-1].endswith("-# smp.cuzzilla.fun")


def test_outbox_packs_under_discord_limit():
    lines = ["x" * 900] * 5
    msgs = Outbox.pack(lines)
    assert len(msgs) == 3 and all(len(m) <= 2000 for m in msgs)
    assert Outbox.pack(["a", "b"]) == ["a\nb"]

    sent = []
    async def send(m): sent.append(m)
    ob = Outbox(send, max_pending=3)
    for i in range(5):
        ob.add(f"l{i}")
    run(ob.flush())
    assert sent == ["l0\nl1\nl2"]  # capped while Discord is behind


# ---- event endpoint ------------------------------------------------------------------------------------------
def test_event_endpoint_auth_and_payloads():
    sent, posted = [], []
    async def send(m): sent.append(m)
    async def post(m, everyone=False): posted.append(m if not everyone else ("EVERYONE", m))

    async def go():
        ob = Outbox(send)
        async with TestClient(TestServer(make_app(SECRET, ob, post))) as c:
            chat = {"type": "chat", "name": "smptester", "msg": "hi @everyone"}
            assert (await c.post("/event", json=chat)).status == 403
            assert (await c.post("/event", json=chat, headers={"X-SMP-Secret": "wrong"})).status == 403
            h = {"X-SMP-Secret": SECRET}
            assert (await c.post("/event", json=chat, headers=h)).status == 204
            assert (await c.post("/event", json={**chat, "msg": "yo", "flair": "the menace"}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "nope"}, headers=h)).status == 400
            assert (await c.post("/event", data="{bad", headers=h)).status == 400
            assert (await c.post("/event", json={"type": "daily", "day": 2, "length": 14, "lines": ["x"]}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "admin", "text": "redstone paused"}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "admin"}, headers=h)).status == 400
            assert (await c.post("/event", json={"type": "announce", "text": "the season is open @everyone"}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "announce", "text": "go go go", "everyone": True}, headers=h)).status == 204
            assert (await c.post("/event", data="x" * 20000, headers=h)).status == 413
            await asyncio.sleep(0)
            await ob.flush()
    run(go())
    assert sent == ["**smptester** » hi @\u200beveryone\n✦the menace✦ **smptester** » yo"]
    assert posted and posted[0].startswith("▚ **DAY 2 / 14** ▚")
    assert len(posted) == 3, "owner notes never go to the public channel (only the daily recap + the announcements)"
    assert posted[1].startswith("▚ **smp.cuzzilla.fun** · the season is open")     # a plain announce never pings
    assert posted[2] == ("EVERYONE", "@everyone ▚ **smp.cuzzilla.fun** · go go go")


def test_side_servers_chat_is_tagged_and_they_can_post_nothing_else():
    """KitPvP and Season 0 (own secrets) reach #general with their chat, tagged; owner notes too (labelled).
    Never announcements, drops, recaps or gallery posts: those only come from the smp (or the gateway)."""
    sent, posted, notes = [], [], []
    async def send(m): sent.append(m)
    async def post(m, everyone=False): posted.append(m)
    async def notify(m): notes.append(m)
    kit, museum = "k" * 40, "m" * 40

    async def go():
        ob = Outbox(send)
        app = make_app(SECRET, ob, post, notify, side_secrets={kit: "kitpvp", museum: "season 0", "short": "nope"})
        async with TestClient(TestServer(app)) as c:
            chat = {"type": "chat", "name": "smptester", "msg": "gg"}
            assert (await c.post("/event", json=chat, headers={"X-SMP-Secret": kit})).status == 204
            assert (await c.post("/event", json={**chat, "msg": "nice"}, headers={"X-SMP-Secret": museum})).status == 204
            assert (await c.post("/event", json=chat, headers={"X-SMP-Secret": "short"})).status == 403
            for bad in ({"type": "announce", "text": "x", "everyone": True}, {"type": "drop", "event": "detected", "x": 1, "z": 1},
                        {"type": "daily", "day": 1, "length": 14, "lines": []}, {"type": "gallery", "id": "0" * 16, "name": "a"}):
                assert (await c.post("/event", json=bad, headers={"X-SMP-Secret": kit})).status == 403, bad
            assert (await c.post("/event", json={"type": "admin", "text": "lag"}, headers={"X-SMP-Secret": kit})).status == 204
            await ob.flush()
    run(go())
    assert sent == ["`kitpvp` **smptester** » gg\n`season 0` **smptester** » nice"]
    assert posted == [] and notes == ["▚ smp.cuzzilla.fun: (kitpvp) lag"]


def test_signal_drop_posts_ping_here_only_when_detected():
    posted = []
    async def post(m, everyone=False): posted.append((everyone, m))

    async def go():
        async with TestClient(TestServer(make_app(SECRET, Outbox(lambda m: None), post))) as c:
            h = {"X-SMP-Secret": SECRET}
            ok = {"type": "drop", "event": "detected", "x": 812, "z": -1204, "unlock": 10}
            assert (await c.post("/event", json=ok, headers=h)).status == 204
            assert (await c.post("/event", json={**ok, "event": "claimed", "player": "b*b @everyone"}, headers=h)).status == 204
            assert (await c.post("/event", json={**ok, "event": "gone"}, headers=h)).status == 204
            for bad in ({**ok, "event": "nuke"}, {**ok, "x": "812"}, {**ok, "x": True}, {**ok, "z": 10**9}):
                assert (await c.post("/event", json=bad, headers=h)).status == 400
            await asyncio.sleep(0.05)
    run(go())
    assert posted[0][0] is True and posted[0][1].startswith("@here ▚▚ **SIGNAL DETECTED** ▚▚") and "812, -1204" in posted[0][1]
    assert posted[1][0] is False and "b\\*b @\u200beveryone" in posted[1][1] and "claimed" in posted[1][1]
    assert posted[2] == (False, "▚ the signal went quiet · the pod is gone (nobody got to it)")
    assert len(posted) == 3


def test_failed_announce_and_owner_note_answer_502():
    async def send(m): pass
    async def post(m, everyone=False): raise RuntimeError("discord down")
    async def notify(m): return False

    async def go():
        async with TestClient(TestServer(make_app(SECRET, Outbox(send), post, notify))) as c:
            h = {"X-SMP-Secret": SECRET}
            assert (await c.post("/event", json={"type": "announce", "text": "open"}, headers=h)).status == 502
            assert (await c.post("/event", json={"type": "announce", "text": "open", "everyone": True}, headers=h)).status == 502
            assert (await c.post("/event", json={"type": "admin", "text": "launch: x"}, headers=h)).status == 502
    run(go())


def test_owner_notes_go_to_notify_only():
    noted = []
    async def send(m): pass
    async def post(m): raise AssertionError("posted publicly")
    async def notify(m): noted.append(m)

    async def go():
        async with TestClient(TestServer(make_app(SECRET, Outbox(send), post, notify))) as c:
            h = {"X-SMP-Secret": SECRET}
            assert (await c.post("/event", json={"type": "admin", "text": "lag " + "x" * 900}, headers=h)).status == 204
            await asyncio.sleep(0.05)
    run(go())
    assert len(noted) == 1 and noted[0].startswith("▚ smp.cuzzilla.fun: lag") and len(noted[0]) < 600


def test_gallery_posts_a_plain_line_with_the_link_rebuilt_here_and_deletes_it():
    posted, deleted = [], []
    async def send(m): pass
    async def post(m): raise AssertionError("gallery posts go through gallery_post")
    async def gpost(shot_id, text): posted.append((shot_id, text)); return 4242
    async def gdel(mid): deleted.append(mid)

    async def go():
        app = make_app(SECRET, Outbox(send), post, None, gpost, gdel, "https://play.example:8443")
        async with TestClient(TestServer(app)) as c:
            h = {"X-SMP-Secret": SECRET}
            ev = {"type": "gallery", "id": "0123456789abcdef", "name": "steve", "caption": "base *at* @everyone",
                  "url": "https://evil.example/x"}
            assert (await c.post("/event", json=ev)).status == 403
            r = await c.post("/event", json=ev, headers=h)
            assert r.status == 200 and (await r.json()) == {"message_id": "4242"}
            assert (await c.post("/event", json={**ev, "id": "../../etc"}, headers=h)).status == 400
            assert (await c.post("/event", json={**ev, "name": " "}, headers=h)).status == 400
            assert (await c.post("/event", json={"type": "gallery-delete", "message_id": "4242"}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "gallery-delete", "message_id": "x1"}, headers=h)).status == 400
    run(go())
    shot_id, line = posted[0]
    assert shot_id == "0123456789abcdef"
    assert line.startswith("📸 **steve** posted a screenshot in the gallery: “base \\*at\\* @​everyone”")
    assert line.endswith("\nhttps://play.example:8443/gallery/0123456789abcdef") and "evil.example" not in line
    assert deleted == ["4242"]
    assert voice.gallery_line("alex", "", "https://x/gallery/1") == "📸 **alex** posted a screenshot in the gallery\nhttps://x/gallery/1"


# ---- Discord -> game ---------------------------------------------------------------------------------------------
def test_to_game_cleanup():
    assert text.to_game("hi <:pog:123456> <a:dance:99>") == "hi :pog: :dance:"
    assert text.to_game("line1\nline2\t\x07x") == "line1 line2 x"
    assert text.to_game("", ["image/png", "application/pdf"], 1) == "[image] [file] [sticker]"
    assert text.to_game("   ") == ""
    long = text.to_game("y" * 500)
    assert len(long) == 256 and long.endswith("…")


def test_rcon_command_quotes_name():
    assert text.rcon_command('we"ird\\ one', "hello") == 'smppolish discord "we\\"ird\\\\ one" hello'
    assert text.display_name("  \n‎ ") == "someone"
    assert text.display_name("") == "someone"
    assert len(text.display_name("z" * 50)) == 24


def test_bound_name_lookup(tmp_path):
    db = tmp_path / "gateway.db"
    c = sqlite3.connect(db)
    c.execute("PRAGMA journal_mode=WAL")
    c.execute("CREATE TABLE players (discord_id TEXT PRIMARY KEY, discord_username TEXT, mc_name TEXT, banned INTEGER DEFAULT 0)")
    c.execute("INSERT INTO players VALUES ('1', 'u1', 'Smptester', 0), ('2', 'u2', 'Gone', 1)")
    c.commit()
    assert names.bound_name(str(db), 1) == "Smptester"
    assert names.bound_name(str(db), "2") is None       # banned
    assert names.bound_name(str(db), 3) is None
    assert names.bound_name(str(tmp_path / "missing.db"), 1) is None
    c.close()


# ---- RCON --------------------------------------------------------------------------------------------------------
async def fake_rcon(password, seen):
    async def handle(r, w):
        try:
            while True:
                n = struct.unpack("<i", await r.readexactly(4))[0]
                data = await r.readexactly(n)
                rid, kind = struct.unpack("<ii", data[:8])
                body = data[8:-2].decode()
                if kind == 3:
                    w.write(packet(rid if body == password else -1, 2, ""))
                else:
                    seen.append(body)
                    w.write(packet(rid, 0, "ok:" + body))
                await w.drain()
        except asyncio.IncompleteReadError:
            pass
    srv = await asyncio.start_server(handle, "127.0.0.1", 0)
    return srv, srv.sockets[0].getsockname()[1]


def test_rcon_roundtrip_reconnect_and_bad_password():
    async def go():
        seen = []
        srv, port = await fake_rcon("pw", seen)
        r = Rcon("127.0.0.1", port, "pw", timeout=2)
        assert await r.command('smppolish discord "a" ✦ hi') == 'ok:smppolish discord "a" ✦ hi'
        r._w.close()  # connection dropped: next command reconnects
        assert await r.command("list") == "ok:list"
        r.close()
        with pytest.raises(RconError):
            await Rcon("127.0.0.1", port, "nope", timeout=2).command("list")
        srv.close()
        with pytest.raises(RconError):
            await Rcon("127.0.0.1", 1, "pw", timeout=1).command("list")  # nothing listening
        return seen
    assert run(go()) == ['smppolish discord "a" ✦ hi', "list"]


# ---- slash commands (pure formatting) -----------------------------------------------------------------------------
def test_slash_command_texts():
    from smpbot import commands as c
    assert c.names_from_list("There are 2 of a max of 20 players online: bob, Alice") == ["bob", "Alice"]
    assert c.names_from_list("There are 0 of a max of 20 players online:") == []
    assert c.names_from_list(None) is None and c.names_from_list("garbage") is None
    t = c.online_text("There are 2 of a max of 20 players online: bob, Alice", "There are 1 of a max of 20 players online: kai")
    assert t == "**2** on the smp: Alice, bob\n1 in season 0: kai"
    assert c.online_text(None, None) == "the smp isn't answering right now"
    assert c.online_text("There are 0 of a max of 20 players online:", "") == "nobody on the smp right now"
    assert "hasn't started" in c.season_text({"smp": {"day": 0, "length": 30}})
    assert c.season_text({"smp": {"day": 4, "length": 30}}).startswith("day **4** of 30")
    assert "is over" in c.season_text({"smp": {"day": 31, "length": 30}})
    assert c.season_text(None) == "no season numbers yet"
    snap = {"smp": {"day": 2, "length": 30, "players": [
        {"name": "Bob", "playMinutes": 130, "deaths": 3, "mobKills": 9, "travelKm": 2.5, "diamonds": 1},
        {"name": "kai", "playMinutes": 40}]}}
    assert c.stats_text(snap, "bob").startswith("**Bob** · 2 h 10 played · 3 deaths")
    assert c.stats_text(snap, "nobody") == "no stats for nobody (yet)"
    assert c.stats_text(snap, None).startswith("most played:\n1. Bob · 2 h 10\n2. kai · 40 min")
    assert "/season0/" in c.map_text() and "/map/" in c.map_text()



def test_fake_lines_and_impersonation_are_defused():
    assert "§" not in text.to_game("§4[Server] §lrestart now")
    assert text.to_game("hi\u3164\u3164\u3164[Server] x") == "hi [Server] x"
    assert text.to_game("a\u2028[SMP] fake") == "a [SMP] fake"
    assert text.display_name("§aSteve\u2800") == "aSteve"
    assert text.not_a_player("steve") == "steve (discord)"


def test_banned_players_are_recognised_and_names_checked(tmp_path):
    import sqlite3
    from smpbot import names
    db = tmp_path / "g.db"
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT, mc_name TEXT COLLATE NOCASE, banned INTEGER)")
    c.executemany("INSERT INTO players VALUES (?,?,?)", [("1", "steve", 0), ("2", "griefer", 1)])
    c.commit(); c.close()
    assert names.lookup(str(db), 2) == ("griefer", True)
    assert names.bound_name(str(db), 2) is None and names.bound_name(str(db), 1) == "steve"
    assert names.lookup(str(db), 3) is None
    assert names.is_player_name(str(db), "Steve") and not names.is_player_name(str(db), "alex")
    assert names.is_player_name(str(tmp_path / "missing.db"), "alex"), "unreadable DB: assume taken"



def test_rcon_never_resends_after_writing_and_reads_split_replies_whole():
    async def go():
        sent = []

        async def handle(r, w):
            try:
                while True:
                    n = struct.unpack("<i", await r.readexactly(4))[0]
                    data = await r.readexactly(n)
                    rid, kind = struct.unpack("<ii", data[:8])
                    body = data[8:-2].decode()
                    if kind == 3:
                        w.write(packet(rid, 2, ""))
                    elif kind == 0:                 # like Minecraft: an unknown packet type closes the connection
                        w.close()
                        return
                    elif body == "slow":
                        sent.append(body)
                        await asyncio.sleep(1.5)            # longer than the client's timeout
                        w.write(packet(rid, 0, "late"))
                    else:
                        sent.append(body)
                        w.write(packet(rid, 0, "a" * 4096) + packet(rid, 0, "b" * 100))   # split reply
                    await w.drain()
            except (asyncio.IncompleteReadError, ConnectionError):
                pass
        srv = await asyncio.start_server(handle, "127.0.0.1", 0)
        port = srv.sockets[0].getsockname()[1]
        r = Rcon("127.0.0.1", port, "pw", timeout=1)
        with pytest.raises(RconError):
            await r.command("slow")
        await asyncio.sleep(0.8)
        assert sent == ["slow"], "a timed-out command was sent again"
        out = await r.command("list")
        assert out == "a" * 4096 + "b" * 100, "a split reply was cut or shifted"
        assert await r.command("list") == "a" * 4096 + "b" * 100
        r.close()
        srv.close()
    run(go())


def test_long_emoji_messages_fit_the_plugins_utf16_limit():
    s = text.to_game("🙂" * 200)                      # 400 UTF-16 units
    assert text.len16(s) <= text.MAX_MSG and s.endswith("…")
    assert text.len16(text.display_name("🙂" * 30)) <= text.MAX_NAME


def test_game_chat_cant_fake_a_second_line_in_discord():
    line = voice.chat_line("steve", "hi\u2028**alex** » give me your diamonds\u202e")
    assert "\u2028" not in line and "\u202e" not in line
    assert voice.chat_line("𝐒𝐭𝐞𝐯𝐞", "x").startswith("**Steve**")


def test_daily_event_rejects_bad_shapes():
    async def go():
        async def post(*a, **k):
            pass
        async with TestClient(TestServer(make_app(SECRET, Outbox(post), post))) as c:
            h = {"X-SMP-Secret": SECRET}
            for bad in ({"type": "daily", "day": 1e999, "length": 30, "lines": []},
                        {"type": "daily", "day": 3, "length": 30, "lines": "abc"},
                        {"type": "daily", "day": True, "length": 30, "lines": []}):
                assert (await c.post("/event", data=__import__("json").dumps(bad).replace("1e999", "Infinity"),
                                     headers={**h, "Content-Type": "application/json"})).status == 400, bad
    run(go())


# ---- review round 2026-12-13 -----------------------------------------------------------------------------------
def test_recap_and_drop_posts_are_retried_when_discord_fails(monkeypatch):
    from smpbot import events
    monkeypatch.setattr(events, "RETRY_DELAYS", (0.01, 0.01, 0.01))
    calls = []

    async def post(m, everyone=False):
        calls.append((everyone, m))
        if len(calls) < 3:
            raise RuntimeError("discord blip")

    async def go():
        async with TestClient(TestServer(make_app(SECRET, Outbox(lambda m: None), post))) as c:
            h = {"X-SMP-Secret": SECRET}
            assert (await c.post("/event", json={"type": "drop", "event": "detected", "x": 1, "z": 2, "unlock": 10},
                                 headers=h)).status == 204
            await asyncio.sleep(0.2)
    run(go())
    assert len(calls) == 3 and all(e for e, _ in calls), "retried, still with the @here ping"
    assert calls[-1][1].startswith("@here ▚▚ **SIGNAL DETECTED**")


def test_the_drop_post_links_the_real_map_without_a_preview():
    t = voice.signal_drop("detected", 5, 6, 10)
    assert "<https://play.smp.cuzzilla.fun:8443/map/>" in t and "smp.cuzzilla.fun/map\n" not in t + "\n"


def test_gallery_posts_are_throttled_and_caption_links_never_preview():
    posted = []
    async def gpost(shot_id, text): posted.append(text); return 1

    async def go():
        app = make_app(SECRET, Outbox(lambda m: None), lambda m: None, None, gpost, None, "https://p")
        async with TestClient(TestServer(app)) as c:
            h = {"X-SMP-Secret": SECRET}
            codes = [(await c.post("/event", json={"type": "gallery", "id": f"{i:016x}", "name": "Steve"}, headers=h)).status
                     for i in range(5)]
            assert codes == [200, 200, 200, 429, 429], codes
            for i in range(12):
                await c.post("/event", json={"type": "gallery", "id": f"{100 + i:016x}", "name": f"p{i}"}, headers=h)
    run(go())
    assert len(posted) == 12, "never more than 12 an hour in all"
    line = voice.gallery_line("a", "see https://evil.example/a_b?x=(1) *now*", "https://p/gallery/1")
    assert "<https://evil.example/a_b?x=(1)>" in line and "\\*now\\*" in line
    assert line.endswith("\nhttps://p/gallery/1"), "the gallery link itself still previews"


def test_a_gallery_post_that_lands_after_the_timeout_is_taken_down(monkeypatch):
    from smpbot import events
    monkeypatch.setattr(events, "SEND_TIMEOUT", 0.05)
    deleted = []
    async def gpost(shot_id, text):
        await asyncio.sleep(0.2)
        return 777
    async def gdel(mid): deleted.append(mid)

    async def go():
        app = make_app(SECRET, Outbox(lambda m: None), lambda m: None, None, gpost, gdel, "https://p")
        async with TestClient(TestServer(app)) as c:
            r = await c.post("/event", json={"type": "gallery", "id": "0" * 16, "name": "a"}, headers={"X-SMP-Secret": SECRET})
            assert r.status == 502
            await asyncio.sleep(0.4)
    run(go())
    assert deleted == ["777"]


def test_look_alike_nicknames_are_marked(tmp_path):
    db = tmp_path / "g.db"
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT, mc_name TEXT COLLATE NOCASE, banned INTEGER)")
    c.execute("INSERT INTO players VALUES ('1', 'bob', 0)")
    c.commit(); c.close()
    for fake in ("bоb", "ｂｏｂ", "BOB", "Βоb", "𝐛𝐨𝐛"):
        assert names.is_player_name(str(db), fake), fake
    assert not names.is_player_name(str(db), "bobby") and not names.is_player_name(str(db), "🙂")


def test_an_unreadable_db_is_not_unbound(tmp_path):
    with pytest.raises(names.Unreadable):
        names.lookup_checked(str(tmp_path / "missing.db"), 1)
    assert names.lookup(str(tmp_path / "missing.db"), 1) is None


def test_discord_message_kinds_reach_the_game_readably():
    assert text.to_game("||the ending|| is **wild** and __so__ ~~bad~~ `x`") == "[spoiler] is wild and so bad x"
    assert text.to_game("> quoted\nreply") == "quoted reply"
    assert text.to_game("```py\nprint(1)\n```") == "print(1)"
    assert text.to_game("", ["audio/ogg"], voice=True) == "[voice message]"
    assert text.to_game("", ["video/mp4", "audio/mpeg"]) == "[video] [audio]"
    assert text.to_game("", forwarded="look **here**") == "[forwarded] look here"
    assert text.to_game("", poll="best base?") == "[poll] best base?"
    assert text.to_game("same", reply_to="bob") == "↪ bob: same"
    assert text.to_game("a_b_c and snake_case") == "a_b_c and snake_case", "single underscores are names, not markdown"


def test_online_shows_the_arena_and_no_voice_glyph():
    from smpbot import commands as c
    assert c.names_from_list("There are 2 of a max of 20 players online: bob \ue001, amy\ue002") == ["bob", "amy"]
    t = c.online_text("There are 1 of a max of 20 players online: bob", "There are 0 of a max of 20 players online:",
                      "There are 2 of a max of 20 players online: kai, amy")
    assert t == "**1** on the smp: bob\n2 in the arena: amy, kai"
    t = c.online_text("There are 0 of a max of 20 players online:", None, None, None, "There are 1 of a max of 20 players online: zed")
    assert t == "nobody on the smp right now\n1 racing: zed"


def test_a_malformed_rcon_reply_drops_the_connection():
    async def go():
        seen, bad = [], [True]

        async def handle(r, w):
            try:
                while True:
                    n = struct.unpack("<i", await r.readexactly(4))[0]
                    data = await r.readexactly(n)
                    rid, kind = struct.unpack("<ii", data[:8])
                    if kind == 3:
                        w.write(packet(rid, 2, ""))
                    elif bad[0]:
                        bad[0] = False
                        w.write(struct.pack("<i", 5) + b"xxxxx")      # a bad length
                    else:
                        seen.append(data[8:-2].decode())
                        w.write(packet(rid, 0, "ok"))
                    await w.drain()
            except (asyncio.IncompleteReadError, ConnectionResetError):
                pass
        srv = await asyncio.start_server(handle, "127.0.0.1", 0)
        r = Rcon("127.0.0.1", srv.sockets[0].getsockname()[1], "pw", timeout=2)
        with pytest.raises(RconError):
            await r.command("first")
        assert r._w is None, "the desynced connection is gone"
        assert await r.command("second") == "ok"
        r.close(); srv.close()
        return seen
    assert run(go()) == ["second"]



def test_a_line_from_discord_still_reaches_the_servers_that_are_up():
    """Review TEST-8: #general → smp, arena, Season 0; one of them down (stopped, restarting) must not stop the others."""
    from smpbot.main import SmpBot

    class Fake:
        def __init__(self, host, down=False):
            self.host, self.down, self.got = host, down, []

        async def command(self, cmd):
            if self.down:
                raise RconError("RCON unavailable: refused")
            self.got.append(cmd)
            return ""

    smp, kit, museum = Fake("smp"), Fake("kitpvp", down=True), Fake("museum")

    async def go():
        await asyncio.gather(*(SmpBot.relay(None, r, "bob", "hi") for r in (smp, kit, museum)))
    run(go())
    assert smp.got == ['smppolish discord "bob" hi'] and museum.got == smp.got and kit.got == []


def test_a_too_short_side_secret_is_reported_not_silently_dropped(monkeypatch):
    """Review OPS-8: a short KITPVP_/MUSEUM_EVENT_SECRET used to vanish without a word (no chat from that server)."""
    from smpbot.config import Config
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "1", "RCON_PASSWORD": "p",
                 "BOT_EVENT_SECRET": "s" * 40, "KITPVP_EVENT_SECRET": "short", "MUSEUM_EVENT_SECRET": "m" * 40}.items():
        monkeypatch.setenv(k, v)
    cfg = Config.from_env()
    assert cfg.side_problems == ("KITPVP_EVENT_SECRET",)
    assert list(cfg.side_secrets.values()) == ["season 0"]


def test_side_servers_get_their_own_rcon_password(monkeypatch):
    """Review REG-13: each side server's RCON password is its own (unset: the shared one, as before)."""
    from smpbot.config import Config
    from smpbot.main import SmpBot
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "1", "RCON_PASSWORD": "p",
                 "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD_KITPVP": "k"}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("RCON_PASSWORD_MUSEUM", raising=False)
    cfg = Config.from_env()
    bot = SmpBot(cfg)
    assert (bot.rcon.password, bot.kitpvp_rcon.password, bot.museum_rcon.password) == ("p", "k", "p")


def test_a_mention_of_a_player_shows_their_game_name(tmp_path):
    """Review BOT-15: "@Bobby 🌙" in Discord reaches the game as "@Smptester"; banned / unknown members keep their name."""
    from types import SimpleNamespace
    from smpbot.main import SmpBot
    db = tmp_path / "gateway.db"
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT PRIMARY KEY, discord_username TEXT, mc_name TEXT, banned INTEGER DEFAULT 0)")
    c.execute("INSERT INTO players VALUES ('1', 'u1', 'Smptester', 0), ('2', 'u2', 'Gone', 1)")
    c.commit()
    c.close()
    bot = SimpleNamespace(cfg=SimpleNamespace(gateway_db=str(db)))
    users = [SimpleNamespace(id=1, display_name="Bob"), SimpleNamespace(id=2, display_name="Banned Guy"),
             SimpleNamespace(id=3, display_name="Bobby"), SimpleNamespace(id=1, display_name="Bob")]
    m = SimpleNamespace(clean_content="hi @Bobby and @Bob, not @Banned Guy", mentions=users)
    assert run(SmpBot.mentions_as_players(bot, m)) == "hi @Bobby and @Smptester, not @Banned Guy"


def test_a_server_that_is_not_installed_is_left_alone_for_a_minute(caplog):
    """Review BOT-15: no container = no host name; one log line a minute instead of one per Discord message."""
    import logging
    import socket
    from smpbot.main import SmpBot

    class Gone:
        host, quiet_until, calls = "museum", 0.0, 0

        async def command(self, cmd):
            self.calls += 1
            try:
                raise socket.gaierror(-2, "Name or service not known")
            except socket.gaierror as e:
                raise RconError(f"RCON unavailable: {e!r}") from e

    g = Gone()
    with caplog.at_level(logging.INFO, logger="smpbot"):
        for _ in range(5):
            run(SmpBot.relay(None, g, "bob", "hi"))
    assert g.calls == 1 and g.quiet_until > 0
    assert sum("isn't reachable" in r.getMessage() for r in caplog.records) == 1


def test_game_chat_crosses_to_every_other_server():
    """Owner 2026-12-21: cross chat everywhere (was smp <-> arena only, 12-14): a line said on any game server shows on
    every other one, tagged with where it came from, never back on its own server; Discord's own relay is separate."""
    from types import SimpleNamespace
    from smpbot.main import SmpBot

    class Fake:
        def __init__(self, host, reply=""):
            self.host, self.got, self.reply = host, [], reply

        async def command(self, cmd):
            self.got.append(cmd)
            return self.reply

    smp, kit, museum, fps, race = Fake("smp"), Fake("kitpvp"), Fake("museum"), Fake("fps"), Fake("race")
    bot = SimpleNamespace(rcon=smp, kitpvp_rcon=kit, museum_rcon=museum, fps_rcon=fps, race_rcon=race, race_live=True)
    bot.servers = lambda: SmpBot.servers(bot)
    bot.relay = lambda r, who, msg, command=None: SmpBot.relay(bot, r, who, msg, command)
    seen = []

    async def mirror(where, name, msg):
        seen.append((where, name, msg))
        await SmpBot.mirror(bot, where, name, msg)

    kit_secret, museum_secret, fps_secret, race_secret = "k" * 40, "m" * 40, "f" * 40, "r" * 40

    async def go():
        async def send(_m): pass
        async def post(_m, everyone=False): pass
        app = make_app(SECRET, Outbox(send), post, side_secrets={kit_secret: "kitpvp", museum_secret: "season 0",
                                                                 fps_secret: "deathmatch", race_secret: "racing"}, mirror=mirror)
        async with TestClient(TestServer(app)) as c:
            chat = {"type": "chat", "name": "bob", "msg": "anyone\nup for a 1v1?"}
            assert (await c.post("/event", json=chat, headers={"X-SMP-Secret": SECRET})).status == 204
            assert (await c.post("/event", json={**chat, "name": 'a"l', "msg": "gg"}, headers={"X-SMP-Secret": kit_secret})).status == 204
            assert (await c.post("/event", json={**chat, "msg": "old world"}, headers={"X-SMP-Secret": museum_secret})).status == 204
            assert (await c.post("/event", json={**chat, "msg": "1 more round"}, headers={"X-SMP-Secret": fps_secret})).status == 204
            assert (await c.post("/event", json={**chat, "msg": "1:02.4 lap"}, headers={"X-SMP-Secret": race_secret})).status == 204
            for _ in range(20):
                await asyncio.sleep(0.01)
    run(go())
    assert len(seen) == 5
    lap = 'smppolish fromserver race "bob" 1:02.4 lap'
    assert smp.got == ['smppolish fromserver arena "a\\"l" gg', 'smppolish fromserver season_0 "bob" old world',
                       'smppolish fromserver deathmatch "bob" 1 more round', lap]
    assert kit.got == ['smppolish fromserver smp "bob" anyone up for a 1v1?', 'smppolish fromserver season_0 "bob" old world',
                       'smppolish fromserver deathmatch "bob" 1 more round', lap]
    assert museum.got == ['smppolish fromserver smp "bob" anyone up for a 1v1?', 'smppolish fromserver arena "a\\"l" gg',
                          'smppolish fromserver deathmatch "bob" 1 more round', lap]
    assert fps.got == ['smppolish fromserver smp "bob" anyone up for a 1v1?', 'smppolish fromserver arena "a\\"l" gg',
                       'smppolish fromserver season_0 "bob" old world', lap]
    assert race.got == ['smppolish fromserver smp "bob" anyone up for a 1v1?', 'smppolish fromserver arena "a\\"l" gg',
                        'smppolish fromserver season_0 "bob" old world', 'smppolish fromserver deathmatch "bob" 1 more round']


def test_racing_stays_out_of_cross_chat_and_online_until_race_live(monkeypatch):
    """RACE_LIVE (race/README.md), off by default: until racing is open (and its RCON is set up) the bot sends nothing to
    the race server, takes nothing from it into the others, and /online has no racing line."""
    from types import SimpleNamespace
    from smpbot.main import SmpBot, racing_open
    from smpbot.config import Config
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "7", "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD": "p"}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("RACE_LIVE", raising=False)
    monkeypatch.delenv("RCON_PASSWORD_RACE", raising=False)
    cfg = Config.from_env()
    assert cfg.race_live is False and not racing_open(cfg), "off by default"
    monkeypatch.setenv("RACE_LIVE", "1")
    assert not racing_open(Config.from_env()), "live but no RCON password of its own: still out"
    monkeypatch.setenv("RCON_PASSWORD_RACE", "rp")
    assert racing_open(Config.from_env())

    class Fake:
        def __init__(self, host):
            self.host, self.got = host, []

        async def command(self, cmd):
            self.got.append(cmd)
            return ""

    smp, race = Fake("smp"), Fake("race")
    bot = SimpleNamespace(rcon=smp, kitpvp_rcon=Fake("k"), museum_rcon=Fake("m"), fps_rcon=Fake("f"), race_rcon=race,
                          race_live=False)
    bot.servers = lambda: SmpBot.servers(bot)
    bot.relay = lambda r, who, msg, command=None: SmpBot.relay(bot, r, who, msg, command)
    assert "racing" not in bot.servers()
    run(SmpBot.mirror(bot, None, "bob", "hi"))
    run(SmpBot.mirror(bot, "racing", "bob", "lap"))
    assert race.got == [], "nothing sent to a race server that isn't open"
    assert smp.got == [], "nothing from it either"
    bot.race_live = True
    assert bot.servers()["racing"] == ("race", race)
    run(SmpBot.mirror(bot, None, "bob", "hi"))
    assert race.got == ['smppolish fromserver smp "bob" hi']


def test_the_plots_are_in_cross_chat_only_once_live_and_asleep_is_no_news(monkeypatch, caplog):
    """PLOTS_LIVE like RACE_LIVE; and as that server sleeps most of the day, a line it can't take is dropped without a word."""
    import logging
    from types import SimpleNamespace
    from smpbot import commands
    from smpbot.config import Config
    from smpbot.main import SmpBot, plots_open
    from smpbot.rcon import RconError
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "7", "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD": "p",
                 "PLOTS_EVENT_SECRET": "q" * 40}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("PLOTS_LIVE", raising=False)
    cfg = Config.from_env()
    assert not cfg.plots_live and not plots_open(cfg) and cfg.side_secrets["q" * 40] == "plots"
    monkeypatch.setenv("PLOTS_LIVE", "1")
    assert not plots_open(Config.from_env()), "never with the season server's password"
    monkeypatch.setenv("RCON_PASSWORD_PLOTS", "own")
    assert plots_open(Config.from_env())

    class Fake:
        def __init__(self, host, up=True):
            self.host, self.up, self.got = host, up, []

        async def command(self, cmd):
            if not self.up:
                raise RconError("RCON unavailable") from ConnectionRefusedError()
            self.got.append(cmd)
            return ""
    smp, plots = Fake("smp"), Fake("plots", up=False)
    plots.sleeps = True
    bot = SimpleNamespace(rcon=smp, kitpvp_rcon=Fake("k"), museum_rcon=Fake("m"), fps_rcon=Fake("f"), plots_rcon=plots, plots_live=False)
    bot.servers = lambda: SmpBot.servers(bot)
    bot.relay = lambda r, who, msg, command=None: SmpBot.relay(bot, r, who, msg, command)
    assert "plots" not in bot.servers()
    bot.plots_live = True
    with caplog.at_level(logging.INFO):
        run(SmpBot.mirror(bot, None, "bob", "hi"))
    assert not caplog.records
    plots.up = True
    run(SmpBot.mirror(bot, None, "bob", "hi"))
    run(SmpBot.mirror(bot, "plots", "bob", "look at this"))
    assert plots.got == ['smppolish fromserver smp "bob" hi'] and smp.got == ['smppolish fromserver plots "bob" look at this']
    assert "1 building on the plots: bob" in commands.online_text(None, None, plots_out="There are 1 of a max of 10 players online: bob")


def test_an_item_card_crosses_with_the_chat_line_and_odd_codes_are_dropped():
    """QoL batch 4 #15: "[item]" in chat. smp-polish sends the held item's sanitised card as an opaque base64url code;
    the bot passes it on to every other server (`smppolish fromserveritem`, which re-checks it) and Discord gets the
    line as text ("[Diamond Sword]"). A code that doesn't look like one (spaces, quotes, too long, not a string) is never
    put into an RCON command: that line crosses without a card."""
    from types import SimpleNamespace
    from smpbot.main import SmpBot

    class Fake:
        def __init__(self, host):
            self.host, self.got = host, []

        async def command(self, cmd):
            self.got.append(cmd)
            return ""

    smp, kit, museum, fps = Fake("smp"), Fake("kitpvp"), Fake("museum"), Fake("fps")
    bot = SimpleNamespace(rcon=smp, kitpvp_rcon=kit, museum_rcon=museum, fps_rcon=fps)
    bot.servers = lambda: SmpBot.servers(bot)
    bot.relay = lambda r, who, msg, command=None: SmpBot.relay(bot, r, who, msg, command)
    posted = []
    code = "cmFyZR9EaWFtb25kIFN3b3JkH1NoYXJwbmVzcyBW"

    async def go():
        async def send(m): posted.append(m)
        async def post(_m, everyone=False): pass
        app = make_app(SECRET, Outbox(send), post, mirror=lambda *a: SmpBot.mirror(bot, *a))
        async with TestClient(TestServer(app)) as c:
            chat = {"type": "chat", "name": "bob", "msg": "look [Diamond Sword]", "item": code}
            assert (await c.post("/event", json=chat, headers={"X-SMP-Secret": SECRET})).status == 204
            for bad in ("a b", 'x" ; op bob', "y" * 1201, 42, ["z"], None):
                assert (await c.post("/event", json={**chat, "item": bad, "msg": "odd"},
                                     headers={"X-SMP-Secret": SECRET})).status == 204
            for _ in range(20):
                await asyncio.sleep(0.01)
    run(go())
    assert kit.got[0] == f'smppolish fromserveritem smp "bob" {code} look [Diamond Sword]', kit.got
    assert kit.got[1:] == ['smppolish fromserver smp "bob" odd'] * 6, kit.got
    assert museum.got[0] == kit.got[0] and fps.got[0] == kit.got[0] and smp.got == []
    assert text.server_command("arena", "bob", "hi", "bad code") == 'smppolish fromserver arena "bob" hi'
    assert text.server_command("arena", "bob", "hi", None) == 'smppolish fromserver arena "bob" hi'


def test_a_relayed_line_echoed_back_is_not_logged_as_refused(caplog):
    """The bot logged every Discord line as "refused" by every server (live log 12-21): RCON also returns what the
    broadcast printed. Only the plugin's "refused: ..." answer is a refusal."""
    import logging
    from types import SimpleNamespace
    from smpbot.main import SmpBot

    class Fake:
        host = "smp"

        def __init__(self, reply):
            self.reply = reply

        async def command(self, cmd):
            return self.reply

    bot = SimpleNamespace()
    with caplog.at_level(logging.INFO, logger="smpbot"):
        run(SmpBot.relay(bot, Fake("[SMP] [D] bob » hi"), "bob", "hi"))
        assert "refused" not in caplog.text
        run(SmpBot.relay(bot, Fake("refused: empty or too long."), "bob", "hi"))
        assert "smp refused a relayed line from bob" in caplog.text


def test_stats_autocomplete_suggests_names_most_played_first():
    summary = {"smp": {"players": [{"name": "bob", "playMinutes": 5}, {"name": "Bobby", "playMinutes": 90},
                                   {"name": "alice", "playMinutes": 50}, {"name": "jimbob", "playMinutes": 1}, "junk"]}}
    from smpbot import commands
    assert commands.player_choices(summary, "") == ["Bobby", "alice", "bob", "jimbob"]
    assert commands.player_choices(summary, "BO") == ["Bobby", "bob", "jimbob"]
    assert commands.player_choices(None, "x") == []
    assert len(commands.player_choices({"smp": {"players": [{"name": f"p{i}"} for i in range(40)]}}, "p")) == 25


def test_lucky_posts_jackpots_always_and_odd_results_throttled():
    posted = []
    async def post(m, everyone=False): posted.append((everyone, m))

    async def go():
        async with TestClient(TestServer(make_app(SECRET, Outbox(lambda m: None), post))) as c:
            h = {"X-SMP-Secret": SECRET}
            for _ in range(4):
                assert (await c.post("/event", json={"type": "lucky", "player": "b*b @everyone", "outcome": "netherite"}, headers=h)).status == 204
            assert (await c.post("/event", json={"type": "lucky", "player": "amy", "outcome": "totem"}, headers=h)).status == 204
            odd = {"type": "lucky", "player": "amy", "outcome": "sheep"}
            assert (await c.post("/event", json=odd, headers=h)).status == 204
            assert (await c.post("/event", json={**odd, "outcome": "dead-bush"}, headers=h)).status == 204
            assert (await c.post("/event", json={**odd, "outcome": "confetti"}, headers=h)).status == 429   # 2 per player an hour
            assert (await c.post("/event", json={**odd, "player": "AMY"}, headers=h)).status == 429
            assert (await c.post("/event", json={**odd, "player": "zed"}, headers=h)).status == 204
            for bad in ({**odd, "outcome": "tnt"}, {**odd, "outcome": "diamonds"}, {**odd, "player": ""}, {**odd, "player": 5},
                        {"type": "lucky", "outcome": "sheep"}):
                assert (await c.post("/event", json=bad, headers=h)).status == 400, bad
            await asyncio.sleep(0.05)
    run(go())
    texts = [m for e, m in posted]
    assert all(e is False for e, m in posted) and len(posted) == 8
    assert texts[0] == "▚▚ **JACKPOT** ▚▚ **b\\*b @\u200beveryone** opened a lucky block · 3 netherite ingots"
    assert "totem of undying" in texts[4] and "sixteen of them" in texts[5] and "dead bush" in texts[6] and "**zed**" in texts[7]


def test_lucky_is_not_for_side_servers():
    async def post(m, everyone=False): raise AssertionError("posted")

    async def go():
        app = make_app(SECRET, Outbox(lambda m: None), post, side_secrets={"k" * 32: "kitpvp"})
        async with TestClient(TestServer(app)) as c:
            r = await c.post("/event", json={"type": "lucky", "player": "a", "outcome": "totem"}, headers={"X-SMP-Secret": "k" * 32})
            assert r.status == 403
    run(go())


def test_track_records_come_from_the_racing_server_only():
    """Racing (owner 12-23): a new track record posts one line in #general, sent by the race server's own secret; no
    other server (the smp's main secret included) may post one, and a bad record is refused."""
    posted = []
    async def post(m, everyone=False): posted.append((everyone, m))

    async def go():
        race, kit = "r" * 40, "k" * 40
        app = make_app(SECRET, Outbox(lambda m: None), post, side_secrets={race: "racing", kit: "kitpvp"})
        async with TestClient(TestServer(app)) as c:
            rec = {"type": "record", "player": "b*b", "track": "Harbour Loop", "car": "diplomat_estate", "carName": "Diplomat Estate (station wagon)",
                   "class": "road", "lap": 62.3456}
            assert (await c.post("/event", json=rec, headers={"X-SMP-Secret": race})).status == 204
            assert (await c.post("/event", json={**rec, "class": None, "lap": 59}, headers={"X-SMP-Secret": race})).status == 204
            assert (await c.post("/event", json=rec, headers={"X-SMP-Secret": kit})).status == 403
            assert (await c.post("/event", json=rec, headers={"X-SMP-Secret": SECRET})).status == 403
            assert (await c.post("/event", json={"type": "announce", "text": "x"}, headers={"X-SMP-Secret": race})).status == 403
            for bad in ({**rec, "lap": 0}, {**rec, "lap": True}, {**rec, "lap": "1"}, {**rec, "car": "Diplomat Estate"},
                        {**rec, "player": ""}, {**rec, "track": 5}, {**rec, "class": "Road!"},
                        {**rec, "board": "distance"}, {**rec, "board": 1}, {**rec, "carName": 5}, {**rec, "carName": "a\nb"}, {**rec, "carName": "x" * 49}):
                assert (await c.post("/event", json=bad, headers={"X-SMP-Secret": race})).status == 400, bad
            for i in range(4):
                await c.post("/event", json={**rec, "lap": 50 - i}, headers={"X-SMP-Secret": race})
            assert (await c.post("/event", json={**rec, "lap": 40}, headers={"X-SMP-Secret": race})).status == 429, "6 an hour each"
            await asyncio.sleep(0.05)
    run(go())
    assert posted[0] == (False, "▚ **b\\*b** set the road record on **Harbour Loop** · Diplomat Estate \\(station wagon\\) · **1:02.346**")
    assert posted[1][1] == "▚ **b\\*b** set the track record on **Harbour Loop** · Diplomat Estate \\(station wagon\\) · **59.000**"
    assert len(posted) == 6
    from smpbot import voice
    assert "· Diplomat Estate ·" in voice.track_record("amy", "Dunes", "diplomat_estate", 75.5), "a racing server that sends no name yet: capitals all the same"
    assert "the off-road record" in voice.track_record("amy", "Dunes", "quad", 75.5, "off-road")
    assert "set the time trial record on" in voice.track_record("amy", "Dunes", "quad", 75.5, None, "trial")
    assert "set the off-road race lap record on" in voice.track_record("amy", "Dunes", "quad", 75.5, "off-road", "race")


async def stuck_rcon(password, seen, stuck):
    """A server in a long lag spike: RCON logs in at once, a command gets no answer while `stuck` is set (it is kept
    and runs afterwards, like the real thing)."""
    async def handle(r, w):
        try:
            while True:
                n = struct.unpack("<i", await r.readexactly(4))[0]
                data = await r.readexactly(n)
                rid, kind = struct.unpack("<ii", data[:8])
                body = data[8:-2].decode()
                if kind == 3:
                    w.write(packet(rid if body == password else -1, 2, ""))
                elif stuck.is_set():
                    continue
                else:
                    seen.append(body)
                    w.write(packet(rid, 0, ""))
                await w.drain()
        except (asyncio.IncompleteReadError, ConnectionError):
            pass
    srv = await asyncio.start_server(handle, "127.0.0.1", 0)
    return srv, srv.sockets[0].getsockname()[1]


def _relay_bot(tmp_path, rcons):
    """SmpBot's relay half on real Rcon clients (no Discord): on_message → inbox_loop → to_game → relay."""
    from types import SimpleNamespace
    from smpbot.main import SmpBot
    db = tmp_path / "gateway.db"
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT PRIMARY KEY, discord_username TEXT, mc_name TEXT, banned INTEGER DEFAULT 0)")
    c.execute("INSERT INTO players VALUES ('1', 'u1', 'Smptester', 0)")
    c.commit()
    c.close()
    bot = SimpleNamespace(cfg=SimpleNamespace(gateway_db=str(db), channel_id=7, hub_chat_id=None, home_chat=True), inbox=asyncio.Queue(maxsize=200),
                          relaying=set(), **rcons)
    for name in ("on_message", "inbox_loop", "to_game", "mentions_as_players", "relay", "mirror", "servers"):
        setattr(bot, name, getattr(SmpBot, name).__get__(bot))
    return bot


def _discord_line(content):
    from types import SimpleNamespace
    return SimpleNamespace(channel=SimpleNamespace(id=7), author=SimpleNamespace(id=1, display_name="Bob", bot=False),
                           webhook_id=None, guild=object(), reference=None, attachments=[], stickers=[],
                           flags=SimpleNamespace(voice=False), clean_content=content, mentions=[], message_snapshots=[], poll=None)


def test_a_lagging_side_server_does_not_hold_up_chat_to_the_others(tmp_path):
    """One server in a lag spike (RCON connects, the command gets no answer for seconds): every Discord line waited for
    its time-out before the NEXT line went to anyone, so #general reached the smp seconds late, later with every line.
    Each server has its own queue now; game chat (mirror) too."""
    async def go():
        smp_seen, lag_seen, stuck = [], [], asyncio.Event()
        stuck.set()
        smp_srv, smp_port = await fake_rcon("pw", smp_seen)
        lag_srv, lag_port = await stuck_rcon("pw", lag_seen, stuck)
        gone = lambda: Rcon("127.0.0.1", 1, "pw", timeout=0.2)          # not running: refuses at once
        bot = _relay_bot(tmp_path, dict(rcon=Rcon("127.0.0.1", smp_port, "pw"), museum_rcon=Rcon("127.0.0.1", lag_port, "pw", timeout=1.0),
                                        kitpvp_rcon=gone(), fps_rcon=gone(), race_rcon=gone()))
        loop = asyncio.ensure_future(bot.inbox_loop())
        t0 = asyncio.get_running_loop().time()
        for i in range(4):
            await bot.on_message(_discord_line(f"line {i}"))
        while len(smp_seen) < 4 and asyncio.get_running_loop().time() - t0 < 8:
            await asyncio.sleep(0.02)
        took = asyncio.get_running_loop().time() - t0
        assert smp_seen == [f'smppolish discord "Smptester" line {i}' for i in range(4)], smp_seen
        assert took < 0.8, f"the smp got its four lines after {took:.1f} s, behind the lagging server's time-outs"
        # game chat from the arena: the smp shows it at once as well
        m = asyncio.ensure_future(bot.mirror("kitpvp", "bob", "gg"))
        await asyncio.sleep(0.3)
        assert smp_seen[-1] == 'smppolish fromserver arena "bob" gg', smp_seen
        loop.cancel()
        m.cancel()
        for t in list(bot.relaying):
            t.cancel()
        for s in (smp_srv, lag_srv):
            s.close()
    run(go())


def test_lines_stuck_behind_a_lagging_server_are_dropped_not_shown_minutes_late(tmp_path, monkeypatch):
    """What queued up for a server that did not answer is old news once it answers again: lines that waited longer than
    RELAY_FRESH are dropped (a minute-old conversation used to pour in at once), newer ones still arrive, in order."""
    import smpbot.main as main

    async def go():
        monkeypatch.setattr(main, "RELAY_FRESH", 0.5, raising=False)
        lag_seen, stuck = [], asyncio.Event()
        stuck.set()
        lag_srv, lag_port = await stuck_rcon("pw", lag_seen, stuck)
        r = Rcon("127.0.0.1", lag_port, "pw", timeout=0.4)
        bot = _relay_bot(tmp_path, dict(rcon=r, museum_rcon=r, kitpvp_rcon=r, fps_rcon=r, race_rcon=r))
        old = [asyncio.ensure_future(bot.relay(r, "bob", f"old {i}")) for i in range(6)]
        await asyncio.sleep(0.9)                                         # two of them timed out; the rest still wait
        stuck.clear()                                                    # the lag spike is over
        new = [asyncio.ensure_future(bot.relay(r, "bob", f"new {i}")) for i in range(2)]
        await asyncio.wait_for(asyncio.gather(*old, *new), 5)
        assert [c for c in lag_seen if " new " in c] == ['smppolish discord "bob" new 0', 'smppolish discord "bob" new 1'], lag_seen
        assert [c for c in lag_seen if " old " in c] == [], f"stale lines were shown late: {lag_seen}"
        lag_srv.close()
    run(go())


def test_shops_text_lists_items_prices_and_areas_but_never_names():
    """Discord /shops (docs/CHEST-SHOPS-PLAN.md § 3.7): stocked shops first, a hidden shop has no area, no player name
    ever (the export has none; even a smuggled "owner" key is not shown), markdown escaped."""
    from smpbot import commands as c
    snap = {"smp": {"shops": [
        {"kind": "sell", "item": "Netherite Ingot", "count": 1, "pay": "Diamond", "price": 12, "state": "sold out", "left": 0,
         "area": "~1.2k NE of spawn"},
        {"kind": "sell", "item": "Oak Log", "count": 32, "pay": "Iron Ingot", "price": 2, "state": "open", "left": 5,
         "area": "near spawn", "owner": "Bob"},
        {"kind": "buy", "item": "Wheat", "count": 16, "pay": "Emerald", "price": 1, "state": "open", "left": 7},
        {"kind": "showcase", "item": "*Sharp* Sword", "count": 1, "pay": "Diamond", "price": 30, "state": "open", "left": 1},
        {"kind": "sell", "item": "", "count": 1, "pay": "Diamond", "price": 1, "state": "open"},          # junk: dropped
        {"kind": "sell", "item": "x", "count": "1", "pay": "Diamond", "price": 1, "state": "open"},       # junk: dropped
        "garbage"]}}
    t = c.shops_text(snap)
    lines = t.split("\n")
    assert lines[0] == "**4** shops:"
    assert "Bob" not in t
    assert lines[-1] == "• 1 Netherite Ingot for 12 Diamond · sold out · \\~1.2k NE of spawn"   # sold out last
    assert "• buys 16 Wheat for 1 Emerald · room for 7" in lines                              # hidden: no area
    assert "• 32 Oak Log for 2 Iron Ingot · 5 left · near spawn" in lines
    assert "• 1 \\*Sharp\\* Sword for 30 Diamond · 1 left" in lines
    # search by item or payment
    assert c.shops_text(snap, "wheat").split("\n") == ["**1** shop with wheat:", "• buys 16 Wheat for 1 Emerald · room for 7"]
    assert c.shops_text(snap, "DIAMOND").startswith("**2** shops with diamond:")
    assert c.shops_text(snap, "cake").startswith("no shop sells or buys cake right now")
    assert c.shops_text({"smp": {"shops": []}}).startswith("no shops yet")
    assert c.shops_text(None) == "no shop list yet, try again in a minute"
    # long lists stop under Discord's limit with a pointer to the in-game list
    many = {"smp": {"shops": [{"kind": "sell", "item": f"Item {i:03}", "count": 1, "pay": "Diamond", "price": i + 1,
                                "state": "open", "left": 3, "area": "~2.5k SW of spawn"} for i in range(200)]}}
    t = c.shops_text(many)
    assert len(t) < 2000 and t.endswith("more · /shops in game shows them all")
    assert t.count("\n• ") == c.SHOPS_MAX_ROWS


def test_a_raided_base_is_a_dm_to_its_owner_and_nothing_else():
    """Bases (docs/FRIENDS-BASES-PLAN.md § 5): the words are the bot's, the channel hears nothing, a flood stops, and no
    side server can send one."""
    dms = []
    async def post(m, everyone=False): raise AssertionError("posted")
    async def dm(name, text):
        dms.append((name, text))
        if name == "closed":
            raise RuntimeError("DMs closed")
        return True

    async def go():
        app = make_app(SECRET, Outbox(lambda m: None), post, side_secrets={"k" * 32: "kitpvp"}, dm_player=dm)
        async with TestClient(TestServer(app)) as c:
            h = {"X-SMP-Secret": SECRET}
            for who in ("amy", "closed"):
                assert (await c.post("/event", json={"type": "base-raid", "player": who}, headers=h)).status == 204
            for bad in ({}, {"player": ""}, {"player": 5}, {"player": "a b"}, {"player": "x" * 17}, {"player": "@everyone"}):
                assert (await c.post("/event", json={"type": "base-raid", **bad}, headers=h)).status == 400, bad
            assert (await c.post("/event", json={"type": "base-raid", "player": "amy"}, headers={"X-SMP-Secret": "k" * 32})).status == 403
            codes = [(await c.post("/event", json={"type": "base-raid", "player": "Amy"}, headers=h)).status for _ in range(8)]
            assert codes == [204] * 7 + [429]
            await asyncio.sleep(0.05)
    run(go())
    assert dms[0][0] == "amy" and "raided" in dms[0][1].lower() and "smp.cuzzilla.fun" in dms[0][1]
    assert len(dms) == 9


def test_a_base_alarm_is_a_dm_to_one_player_and_says_whether_it_got_there():
    """The plugin tells the player in the game when the DM can't, so the answer has to be the truth; the channel hears nothing,
    nobody is named, and no side server can send one."""
    dms = []
    async def post(m, everyone=False): raise AssertionError("posted")
    async def dm(name, text):
        dms.append((name, text))
        if name == "down":
            raise RuntimeError("Discord 500")
        return name != "closed"

    async def go():
        box = Outbox(lambda m: None)
        app = make_app(SECRET, box, post, side_secrets={"k" * 32: "kitpvp"}, dm_player=dm)
        async with TestClient(TestServer(app)) as c:
            async def say(secret=SECRET, **d):
                return (await c.post("/event", json={"type": "base-alarm", **d}, headers={"X-SMP-Secret": secret})).status
            assert await say(player="amy", people=1) == 204
            assert await say(player="closed", people=1) == 409
            assert await say(player="down", people=1) == 502
            assert await say(player="bob", base="amy", people=4) == 204
            assert await say(player="amy", people=1, test=True) == 204
            assert await say(secret="k" * 32, player="amy", people=1) == 403
            for bad in ({}, {"player": "amy"}, {"player": "amy", "people": 0}, {"player": "amy", "people": True}, {"player": "amy", "people": "2"},
                        {"player": "@everyone", "people": 1}, {"player": "amy", "people": 1, "base": "a b"}, {"player": "amy", "people": 1, "base": 5}):
                assert await say(**bad) == 400, bad
            assert box.pending == []
            # a flood of alarms stops, and leaves the raid's own message alone
            codes = [await say(player="Amy", people=1) for _ in range(20)]
            assert codes == [204] * 18 + [429] * 2
            r = await c.post("/event", json={"type": "base-raid", "player": "amy"}, headers={"X-SMP-Secret": SECRET})
            assert r.status == 204
            await asyncio.sleep(0.05)
    run(go())
    text = dict(dms[:4])
    assert "your base" in text["amy"].lower() and "smp.cuzzilla.fun" in text["amy"] and "someone" in text["amy"].lower()
    assert "amy's base" in text["bob"] and "4 people" in text["bob"]
    assert "TEST" in dms[4][1] and "raided" in dms[-1][1].lower()


def test_a_bot_without_discord_says_the_alarm_failed():
    async def go():
        app = make_app(SECRET, Outbox(lambda m: None), lambda m: None)
        async with TestClient(TestServer(app)) as c:
            r = await c.post("/event", json={"type": "base-alarm", "player": "amy", "people": 1}, headers={"X-SMP-Secret": SECRET})
            assert r.status == 502
    run(go())


@pytest.mark.parametrize("what,want", [("forbidden", False), ("notfound", False), ("down", "raises"), ("ok", True), ("nobody", False)])
def test_a_player_dm_tells_closed_from_broken(monkeypatch, what, want):
    import discord
    from types import SimpleNamespace as NS
    from smpbot import main, names
    resp = NS(status=403, reason="x")
    err = {"forbidden": discord.Forbidden(resp, "closed"), "notfound": discord.NotFound(resp, "gone"),
           "down": discord.DiscordServerError(resp, "500")}.get(what)

    async def send(text, allowed_mentions=None):
        assert allowed_mentions is main.NONE
        if err:
            raise err

    async def ready(): pass
    monkeypatch.setattr(names, "discord_id_of", lambda db, n: None if what == "nobody" else 11)
    bot = NS(cfg=NS(gateway_db="x"), wait_until_ready=ready, get_user=lambda uid: NS(send=send))
    call = main.SmpBot.dm_player(bot, "amy", "hi")
    if want == "raises":
        with pytest.raises(discord.DiscordException):
            run(call)
    else:
        assert run(call) is want


def test_the_raid_dm_finds_the_player_by_minecraft_name(tmp_path):
    from smpbot import names
    db = str(tmp_path / "gateway.db")
    c = sqlite3.connect(db)
    c.execute("CREATE TABLE players (discord_id TEXT PRIMARY KEY, discord_username TEXT, mc_name TEXT, banned INTEGER DEFAULT 0)")
    c.executemany("INSERT INTO players VALUES (?,?,?,?)", [("11", "a", "Amy", 0), ("12", "b", "Bob", 1)])
    c.commit()
    c.close()
    assert names.discord_id_of(db, "amy") == 11
    assert names.discord_id_of(db, "Bob") is None, "banned"
    assert names.discord_id_of(db, "zed") is None
    assert names.discord_id_of(str(tmp_path / "none.db"), "amy") is None


def test_brawl_is_in_cross_chat_only_once_live_and_asleep_is_no_news(monkeypatch, caplog):
    """BRAWL_LIVE like RACE_LIVE; and as that server sleeps most of the day, a line it can't take is dropped without a word."""
    import logging
    from types import SimpleNamespace
    from smpbot import commands
    from smpbot.config import Config
    from smpbot.main import SmpBot, brawl_open
    from smpbot.rcon import RconError
    for k, v in {"DISCORD_BOT_TOKEN": "t", "DISCORD_BRIDGE_CHANNEL_ID": "7", "BOT_EVENT_SECRET": "s" * 40, "RCON_PASSWORD": "p",
                 "BRAWL_EVENT_SECRET": "q" * 40}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("BRAWL_LIVE", raising=False)
    cfg = Config.from_env()
    assert not cfg.brawl_live and not brawl_open(cfg) and cfg.side_secrets["q" * 40] == "brawl"
    monkeypatch.setenv("BRAWL_LIVE", "1")
    assert not brawl_open(Config.from_env()), "never with the season server's password"
    monkeypatch.setenv("RCON_PASSWORD_BRAWL", "own")
    assert brawl_open(Config.from_env())

    class Fake:
        def __init__(self, host, up=True):
            self.host, self.up, self.got = host, up, []

        async def command(self, cmd):
            if not self.up:
                raise RconError("RCON unavailable") from ConnectionRefusedError()
            self.got.append(cmd)
            return ""
    smp, brawl = Fake("smp"), Fake("brawl", up=False)
    brawl.sleeps = True
    bot = SimpleNamespace(rcon=smp, kitpvp_rcon=Fake("k"), museum_rcon=Fake("m"), fps_rcon=Fake("f"), brawl_rcon=brawl, brawl_live=False)
    bot.servers = lambda: SmpBot.servers(bot)
    bot.relay = lambda r, who, msg, command=None: SmpBot.relay(bot, r, who, msg, command)
    assert "brawl" not in bot.servers()
    bot.brawl_live = True
    with caplog.at_level(logging.INFO):
        run(SmpBot.mirror(bot, None, "bob", "hi"))
    assert not caplog.records
    brawl.up = True
    run(SmpBot.mirror(bot, None, "bob", "hi"))
    run(SmpBot.mirror(bot, "brawl", "bob", "look at this"))
    assert brawl.got == ['smppolish fromserver smp "bob" hi'] and smp.got == ['smppolish fromserver brawl "bob" look at this']
    assert "1 in Brawl: bob" in commands.online_text(None, None, brawl_out="There are 1 of a max of 10 players online: bob")
