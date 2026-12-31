"""End-to-end: real aiohttp app, fake Discord, fake Velocity TCP server."""
import asyncio

import aiohttp
import pytest
from yarl import URL
from aiohttp.test_utils import TestClient, TestServer

from smpgate import mcproto, sessions
from smpgate.app import create_app

SESSION_COOKIE = "__Host-smp_session"    # https: the __Host- names
STATE_COOKIE = "__Host-smp_oauth_state"
from smpgate.config import Config
from smpgate.db import DB
from smpgate.discord import DiscordUser

SECRET = "s" * 40
ORIGIN = "https://play.test:8443"


class FakeDiscord:
    def __init__(self):
        self.members = {"111", "222"}
        self.cache, self.asked = {}, []
        self.users = {"code-ok": DiscordUser("111", "Steve.Builder"), "code-outsider": DiscordUser("999", "rando")}

    def authorize_url(self, state):
        return f"https://discord.example/authorize?state={state}"

    async def exchange_code(self, code):
        return self.users[code]

    async def is_member(self, uid, force=False):
        """Like the real client: answers from a cache unless forced (login and the revocation round force)."""
        self.asked.append((uid, force))
        if force or uid not in self.cache:
            self.cache[uid] = uid in self.members
        return self.cache[uid]


class FakeVelocity:
    def __init__(self):
        self.received = bytearray()
        self.got_data = asyncio.Event()
        self.writers = []

    async def handle(self, reader, writer):
        self.writers.append(writer)
        writer.write(b"hello-from-velocity")
        await writer.drain()
        while data := await reader.read(65536):
            self.received += data
            self.got_data.set()
        writer.close()


def make_cfg(tmp_path, vport):
    return Config(public_url=ORIGIN, discord_client_id="cid", discord_client_secret="sec",
                  discord_bot_token="bot", guild_id="g", required_role_id=None, session_secret=SECRET,
                  velocity_host="127.0.0.1", velocity_port=vport, forward_host="play.test",
                  db_path=str(tmp_path / "g.db"), recheck_seconds=1)


async def _yes():
    return True


def session_header(uid):
    return {"Cookie": f"{SESSION_COOKIE}={sessions.sign(SECRET, 'session', {'uid': uid})}", "Origin": ORIGIN}


async def with_stack(tmp_path, fn):
    vel = FakeVelocity()
    server = await asyncio.start_server(vel.handle, "127.0.0.1", 0)
    vport = server.sockets[0].getsockname()[1]
    discord = FakeDiscord()
    db = DB(str(tmp_path / "g.db"))
    app = create_app(make_cfg(tmp_path, vport), discord=discord, db=db)
    client = TestClient(TestServer(app))
    await client.start_server()
    try:
        await fn(client, vel, discord, db, vport)
    finally:
        await client.close()
        server.close()


def run(tmp_path, fn):
    asyncio.run(with_stack(tmp_path, fn))


def hs(intent=2):
    return mcproto.frame(mcproto.build_handshake(775, "wss://play.test:8443/connect", 25565, intent))


def ls(name):
    return mcproto.frame(b"\x00" + mcproto.write_string(name) + b"\x22" * 16)


# ---------------------------------------------------------------- tests

def test_login_flow_and_auth(tmp_path):
    async def fn(client, vel, discord, db, vport):
        r = await client.get("/", allow_redirects=False)
        assert r.status == 200 and "Enter with Discord" in await r.text()

        r = await client.get("/login", allow_redirects=False)
        assert r.status == 302
        state = r.headers["Location"].split("state=")[1]
        state_cookie = r.cookies[STATE_COOKIE].value

        # wrong state -> rejected
        r = await client.get("/callback?code=code-ok&state=nope", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={state_cookie}"})
        assert r.status == 400

        # outsider -> rejected, no record
        r = await client.get(f"/callback?code=code-outsider&state={state}", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={state_cookie}"})
        assert r.status == 403 and db.get("999") is None

        # a state works once: the outsider's callback used it up
        r = await client.get(f"/callback?code=code-ok&state={state}", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={state_cookie}"})
        assert r.status == 400, "a replayed state was accepted"
        # a crafted non-ASCII state is a clean 400, not a crash
        r = await client.get("/callback?code=code-ok&state=%C3%A9t%C3%A9", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={state_cookie}"})
        assert r.status == 400
        r = await client.get("/login", allow_redirects=False)
        state = r.headers["Location"].split("state=")[1]
        state_cookie = r.cookies[STATE_COOKIE].value
        r = await client.get(f"/callback?code=code-ok&state={state}", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={state_cookie}"})
        assert r.status == 302
        assert r.headers["Location"] == "/game/"
        cookie = r.cookies[SESSION_COOKIE]
        assert cookie["httponly"] and cookie["secure"] and cookie["samesite"] == "Lax"
        assert db.get("111").mc_name == "steve_builder"

        hdr = {"Cookie": f"{SESSION_COOKIE}={cookie.value}"}
        r = await client.get("/_auth", headers=hdr)
        assert r.status == 204 and r.headers["X-SMP-Player"] == "steve_builder"
        assert (await client.get("/_auth")).status == 401
        r = await client.get("/", headers=hdr, allow_redirects=False)
        assert r.status == 302 and r.headers["Location"].startswith("/game/")

        discord.members.discard("111")
        # the member check is cached (MEMBER_CACHE_SECONDS); the revocation round forces it. Cache expired:
        discord.cache.clear()
        assert (await client.get("/_auth", headers=hdr)).status == 401
        assert ("111", True) in discord.asked, "login must force a fresh membership check"
    run(tmp_path, fn)


def test_auth_is_503_when_discord_is_down_and_a_ban_at_login_is_refused(tmp_path):
    from smpgate.discord import DiscordError

    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")

        async def down(uid, force=False):
            raise DiscordError("down")
        real = discord.is_member
        discord.is_member = down
        assert (await client.get("/_auth", headers=session_header("111"))).status == 503
        discord.is_member = real
        db.set_banned("111", True)
        r = await client.get("/login", allow_redirects=False)
        state = r.headers["Location"].split("state=")[1]
        r = await client.get(f"/callback?code=code-ok&state={state}", allow_redirects=False,
                             headers={"Cookie": f"{STATE_COOKIE}={r.cookies[STATE_COOKIE].value}"})
        assert r.status == 403 and SESSION_COOKIE not in r.cookies, "a banned player got a session"
    run(tmp_path, fn)


def test_cli_moderation_commands(tmp_path, monkeypatch, capsys):
    from smpgate import cli
    from smpgate.db import DB
    monkeypatch.setenv("DB_PATH", str(tmp_path / "g.db"))
    DB(str(tmp_path / "g.db")).login("111", "steve")
    assert cli.main(["list"]) == 0 and "steve" in capsys.readouterr().out
    assert cli.main(["ban", "steve"]) == 0 and "steve banned" in capsys.readouterr().out
    assert cli.main(["forget", "steve"]) == 1, "forgetting a banned player would lift the ban"
    assert cli.main(["unban", "steve"]) == 0
    assert cli.main(["logout", "steve"]) == 0 and DB(str(tmp_path / "g.db")).session_gen("111") == 1
    assert cli.main(["rename", "steve", "Steve"]) == 1, "case-only rename"
    assert cli.main(["nope"]) == 2 and cli.main([]) == 0


def test_connect_requires_auth_and_origin(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        db.login("999", "outsider")
        for headers, status in [
            ({"Origin": ORIGIN}, 401),
            ({**session_header("111"), "Origin": "https://evil.example"}, 403),
            (session_header("999"), 403),
        ]:
            try:
                await client.ws_connect("/connect", headers=headers)
                raise AssertionError("should have failed")
            except aiohttp.WSServerHandshakeError as e:
                assert e.status == status
    run(tmp_path, fn)


def test_bridge_probe_then_raw_with_forced_name(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")

        # 1) Eaglercraft probes are closed without touching Velocity
        for probe in ("text", b"\x01\x02\x00\x01\x00\x03"):
            ws = await client.ws_connect("/connect", headers=session_header("111"))
            if probe == "text":
                await ws.send_str("Accept: MOTD")
            else:
                await ws.send_bytes(probe)
            msg = await ws.receive(timeout=5)
            assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED)
            await ws.close()
        assert not vel.writers

        # 2) raw mode, packets split oddly across frames, client claims to be "Notch"
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        data = hs() + ls("Notch")
        for chunk in (data[:3], data[3:20], data[20:]):
            await ws.send_bytes(chunk)
        msg = await ws.receive(timeout=5)
        assert msg.type == aiohttp.WSMsgType.BINARY and msg.data == b"hello-from-velocity"
        await ws.send_bytes(b"after-login")

        expected_tail = (mcproto.frame(mcproto.build_handshake(775, "play.test", vport, 2))
                         + mcproto.frame(mcproto.build_login_start("steve")) + b"after-login")
        for _ in range(50):
            if vel.received.endswith(b"after-login"):
                break
            await asyncio.sleep(0.05)
        got = bytes(vel.received)
        assert got.startswith(mcproto.PROXY_V2_SIG)
        hdr_len = 16 + int.from_bytes(got[14:16], "big")
        assert got[hdr_len:] == expected_tail
        assert b"Notch" not in got
        await ws.close()
    run(tmp_path, fn)


def test_second_login_start_in_one_message_is_refused(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        db.login("222", "victim")
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        await ws.send_bytes(hs() + ls("x") + ls("victim"))
        msg = await ws.receive(timeout=5)
        assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED)
        assert ws.close_code == 1008
        await asyncio.sleep(0.1)
        assert b"victim" not in bytes(vel.received)
    run(tmp_path, fn)


def test_status_ping_passthrough(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        await ws.send_bytes(hs(intent=1) + mcproto.frame(b"\x00"))
        assert (await ws.receive(timeout=5)).data == b"hello-from-velocity"
        await asyncio.wait_for(vel.got_data.wait(), 5)
        await asyncio.sleep(0.1)
        assert bytes(vel.received).endswith(mcproto.frame(b"\x00"))
        await ws.close()
    run(tmp_path, fn)


def test_revocation_kicks_leaver(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        await ws.send_bytes(hs() + ls("steve"))
        assert (await ws.receive(timeout=5)).data == b"hello-from-velocity"
        discord.members.discard("111")
        msg = await ws.receive(timeout=5)  # recheck_seconds=1
        assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED)
    run(tmp_path, fn)


def test_banned_player_kicked(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("222", "alex")
        ws = await client.ws_connect("/connect", headers=session_header("222"))
        await ws.send_bytes(hs() + ls("alex"))
        assert (await ws.receive(timeout=5)).data == b"hello-from-velocity"
        db.set_banned("222", True)
        msg = await ws.receive(timeout=5)
        assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED)
    run(tmp_path, fn)


def test_velocity_down(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        client.app["cfg"].velocity_port = 1  # nothing listens there
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        await ws.send_bytes(hs() + ls("steve"))
        msg = await ws.receive(timeout=15)
        assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED)
    run(tmp_path, fn)


@pytest.mark.parametrize("path,host", [("/connect/season0", "season0.museum"), ("/connect/kitpvp", "kitpvp.arena"),
                                       ("/connect/fps", "fps.arena"), ("/connect/race", "race.track"), ("/connect/plots", "plots.build"),
                                       ("/connect/brawl", "brawl.arena")])
def test_side_server_route_sends_its_host_same_identity(tmp_path, path, host):
    """/connect/season0 and /connect/kitpvp (the site's /season0/ and /kitpvp/ pages) differ from /connect ONLY in the
    handshake address (Velocity's forced host for that server); the login name is still forced, auth + origin still
    required."""
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        client.app["cfg"].race_live = True       # racing's route only once it's open (test_racing_is_shut_until_race_live)
        client.app["cfg"].plots_live = True      # (and the plots': test_plots.py)
        client.app["plots"].up = _yes
        client.app["cfg"].brawl_live = True
        client.app["brawl"].up = _yes
        try:
            await client.ws_connect(path, headers={"Origin": ORIGIN})
            raise AssertionError("no login must fail")
        except aiohttp.WSServerHandshakeError as e:
            assert e.status == 401
        ws = await client.ws_connect(path, headers=session_header("111"))
        await ws.send_bytes(hs() + ls("Notch"))
        msg = await ws.receive(timeout=5)
        assert msg.type == aiohttp.WSMsgType.BINARY
        await ws.send_bytes(b"after-login")
        for _ in range(50):
            if vel.received.endswith(b"after-login"):
                break
            await asyncio.sleep(0.05)
        got = bytes(vel.received)
        hdr_len = 16 + int.from_bytes(got[14:16], "big")
        assert got[hdr_len:] == (mcproto.frame(mcproto.build_handshake(775, host, vport, 2))
                                 + mcproto.frame(mcproto.build_login_start("steve")) + b"after-login")
        await ws.close()
    run(tmp_path, fn)


def test_launch_gate_shuts_the_smp_but_not_season0_or_the_owner(tmp_path):
    """tools/launch.py sets SMP_OPENS_AT while the season world is being made: members see the opening page and the
    SMP refuses them; Season 0 stays open; the owner gets in. Never opened by the clock alone."""
    async def fn(client, vel, discord, db, vport):
        cfg = client.server.app["cfg"]
        cfg.opens_at = 1.0                                       # long past: still shut (only the launch job opens it)
        cfg.owner_id = "222"
        discord.members |= {"222"}
        db.login("111", "steve")
        db.login("222", "owner")
        r = await client.get("/", headers=session_header("111"), allow_redirects=False)
        assert r.status == 200 and "almost here" in await r.text() and "/season0/" in await r.text() and "/kitpvp/" in await r.text()
        try:
            await client.ws_connect("/connect", headers=session_header("111"))
            raise AssertionError("the SMP must be shut")
        except aiohttp.WSServerHandshakeError as e:
            assert e.status == 403
        ws = await client.ws_connect("/connect/season0", headers=session_header("111"))   # Season 0 stays open
        await ws.close()
        ws = await client.ws_connect("/connect/kitpvp", headers=session_header("111"))    # so does the kitpvp arena
        await ws.close()
        r = await client.get("/", headers=session_header("222"), allow_redirects=False)  # the owner goes straight in
        assert r.status == 302 and r.headers["Location"].startswith("/game/")
        ws = await client.ws_connect("/connect", headers=session_header("222"))
        await ws.close()
        cfg.opens_at = 0.0                                       # gate lifted
        r = await client.get("/", headers=session_header("111"), allow_redirects=False)
        assert r.status == 302
    run(tmp_path, fn)



def test_stats_snapshots_and_page(tmp_path):
    """smp-polish → /internal/stats (secret, never via nginx) → /stats for members: leaderboards, escaping, own row."""
    async def fn(client, vel, discord, db, vport):
        cfg = client.server.app["cfg"]
        cfg.voice_secret = "v" * 40
        db.login("111", "steve")
        snap = {"server": "smp", "day": 3, "length": 30, "firsts": {"death": "bob"}, "viewCap": 12,
                "players": [{"name": "steve", "playMinutes": 125, "deaths": 2, "travelKm": 3.25},
                            {"name": "<b>evil</b>", "playMinutes": 600, "deaths": "lots"}]}
        h = {"X-SMP-Secret": cfg.voice_secret}
        assert (await client.post("/internal/stats", json=snap)).status == 403
        assert (await client.post("/internal/stats", json=snap, headers={**h, "X-Real-IP": "1.2.3.4"})).status == 404
        assert (await client.post("/internal/stats", json={"server": "nope", "players": []}, headers=h)).status == 400
        assert (await client.post("/internal/stats", json=snap, headers=h)).status == 204
        r = await client.get("/stats", allow_redirects=False)
        assert r.status == 302, "members only"
        r = await client.get("/stats", headers=session_header("111"))
        t = await r.text()
        assert r.status == 200 and "Day <b>3</b> of 30" in t and "first death" in t
        assert "Render distance lately: <b>12</b> chunks" in t           # dynamic view distance
        assert "2 h 05" in t and "3.2 km" in t                          # formatted
        assert '<li class="me"><span class="n">' in t and "steve" in t  # own row highlighted
        assert "<b>evil</b>" not in t and "&lt;b&gt;evil&lt;/b&gt;" in t, "names are escaped"
        assert t.index("&lt;b&gt;evil") < t.index(">2. steve") or "1. &lt;b&gt;evil" in t   # 600 min ranks first
        r = await client.get("/stats?s=0", headers=session_header("111"))
        assert "aren't in yet" in await r.text()
        # the bot's slash commands read the same snapshots: secret only, never through nginx
        assert (await client.get("/internal/summary")).status == 403
        assert (await client.get("/internal/summary", headers={**h, "X-Real-IP": "1.2.3.4"})).status == 404
        summary = await (await client.get("/internal/summary", headers=h)).json()
        assert summary["smp"]["day"] == 3 and summary["museum"] is None
        # persisted: a restart keeps the page
        from smpgate import stats as sp
        app2 = {"cfg": cfg}
        sp.load(app2)
        assert app2["stats"]["smp"]["players"][0]["name"] == "steve"
        assert app2["stats"]["smp"]["players"][1]["deaths"] == 0, "bad numbers cleaned"
    run(tmp_path, fn)


def test_kitpvp_stats_tab(tmp_path):
    """The arena's own numbers (KitPvp → StatsExport): kills, K/D only from 10 kills, best streak, bounties."""
    async def fn(client, vel, discord, db, vport):
        cfg = client.server.app["cfg"]
        cfg.voice_secret = "v" * 40
        db.login("111", "steve")
        cfg.kitpvp_secret = "k" * 40
        h = {"X-SMP-Secret": cfg.kitpvp_secret}
        r = await client.get("/stats?s=kitpvp", headers=session_header("111"))
        t = await r.text()
        assert r.status == 200 and "No fights yet" in t and 'href="/kitpvp/"' in t
        snap = {"server": "kitpvp", "players": [
            {"name": "steve", "kills": 12, "deaths": 4, "bestStreak": 6, "bounties": 1, "kit": "archer"},
            {"name": "lucky", "kills": 3, "deaths": 0, "bestStreak": 3, "bounties": 0}]}
        assert (await client.post("/internal/stats", json=snap, headers={"X-SMP-Secret": cfg.voice_secret})).status == 403, \
            "the smp's secret must not post the arena's numbers"
        assert (await client.post("/internal/stats", json=snap, headers=h)).status == 204
        t = await (await client.get("/stats?s=kitpvp", headers=session_header("111"))).text()
        for label in ("kills", "K/D (10+ kills)", "best streak", "bounties claimed"):
            assert f"<h3>{label}</h3>" in t, label
        assert "3.00" in t, "steve's K/D"
        kd = t[t.index("K/D (10+ kills)"):t.index("best streak")]
        assert "lucky" not in kd, "3 kills: no K/D yet"
        assert "playtime" not in t, "SMP boards stay on the SMP tab"
        assert 'class=on>kitpvp' in t
        assert "duels won" not in t, "duels are shut or nobody fought one: no empty board"
        snap["players"][1]["duelWins"] = 2
        assert (await client.post("/internal/stats", json=snap, headers=h)).status == 204
        t = await (await client.get("/stats?s=kitpvp", headers=session_header("111"))).text()
        duels = t[t.index("<h3>duels won</h3>"):]
        assert "1. lucky" in duels[:duels.index("</ol>")] and "steve" not in duels[:duels.index("</ol>")]
    run(tmp_path, fn)



def test_racing_is_shut_until_race_live(tmp_path):
    """RACE_LIVE (race/README.md), off by default: /race/ gets the "not open yet" page (nginx asks /_auth with
    X-SMP-Area: race, a 403 shows /race-closed), /connect/race refuses, /stats has no racing tab and ?s=race is the
    season page. With RACE_LIVE=1 all of it opens."""
    async def fn(client, vel, discord, db, vport):
        cfg = client.server.app["cfg"]
        db.login("111", "steve")
        assert cfg.race_live is False, "off by default"
        race = {**session_header("111"), "X-SMP-Area": "race"}
        assert (await client.get("/_auth", headers=race)).status == 403
        assert (await client.get("/_auth", headers=session_header("111"))).status == 204, "the other pages don't care"
        assert (await client.get("/_auth", headers={"X-SMP-Area": "race"})).status == 401, "logged out: the login first"
        r = await client.get("/race-closed")
        t = await r.text()
        assert r.status == 404 and "isn't open yet" in t and "Server Links" in t
        try:
            await client.ws_connect("/connect/race", headers=session_header("111"))
            raise AssertionError("racing's socket must refuse while it's shut")
        except aiohttp.WSServerHandshakeError as e:
            assert e.status == 403
        for url in ("/stats", "/stats?s=race"):
            t = await (await client.get(url, headers=session_header("111"))).text()
            assert "s=race" not in t and ">racing<" not in t, url
            assert "class=on>this season" in t, url
        cfg.race_live = True
        assert (await client.get("/_auth", headers=race)).status == 204
        t = await (await client.get("/stats", headers=session_header("111"))).text()
        assert 'href="/stats?s=race">racing<' in t
        t = await (await client.get("/stats?s=race", headers=session_header("111"))).text()
        assert "class=on>racing" in t
    run(tmp_path, fn)


@pytest.mark.parametrize("value,live", [(None, False), ("0", False), ("", False), ("1", True), ("true", True)])
def test_race_live_comes_from_the_env_off_by_default(monkeypatch, value, live):
    from smpgate.config import Config
    for k, v in {"PUBLIC_URL": "https://play.example:8443", "SESSION_SECRET": "s" * 40, "DISCORD_CLIENT_ID": "1",
                 "DISCORD_CLIENT_SECRET": "x", "DISCORD_BOT_TOKEN": "t", "GUILD_ID": "2"}.items():
        monkeypatch.setenv(k, v)
    if value is None:
        monkeypatch.delenv("RACE_LIVE", raising=False)
    else:
        monkeypatch.setenv("RACE_LIVE", value)
    assert Config.from_env().race_live is live


def test_race_stats_tab(tmp_path):
    """Racing's numbers (Racing → StatsExport, server "race"): best laps per track and class by the server's clock,
    then wins, podiums, races, km. Only the race server's own secret may post them; every value is escaped."""
    async def fn(client, vel, discord, db, vport):
        cfg = client.server.app["cfg"]
        db.login("111", "steve")
        cfg.race_secret, cfg.fps_secret = "r" * 40, "f" * 40
        cfg.race_live = True
        r = await client.get("/stats?s=race", headers=session_header("111"))
        t = await r.text()
        assert r.status == 200 and "No laps yet" in t and 'href="/race/"' in t and "class=on>racing" in t
        snap = {"server": "race", "players": [
            {"name": "steve", "wins": 2, "podiums": 3, "races": 5, "raceKm": 12.34},
            {"name": "lucky", "wins": 0, "podiums": 1, "races": 1, "raceKm": 1.5}],
            "tracks": [{"name": "Harbour <Loop>", "boards": [
                {"label": "time trial · sport", "rows": [{"name": "steve", "car": "vandal", "lap": 62.3456, "manual": True},
                                            {"name": "lucky", "car": "thunderclap", "lap": 64.0, "manual": "yes"},
                                            {"name": "bad", "car": "x", "lap": -1}, {"name": "bad2", "lap": True}]},
                {"label": "road", "rows": []}]}, "not a track"]}
        assert (await client.post("/internal/stats", json=snap, headers={"X-SMP-Secret": cfg.fps_secret})).status == 403, \
            "the deathmatch's secret must not post racing's numbers"
        assert (await client.post("/internal/stats", json=snap, headers={"X-SMP-Secret": cfg.race_secret})).status == 204
        t = await (await client.get("/stats?s=race", headers=session_header("111"))).text()
        assert "Harbour &lt;Loop&gt;" in t, "escaped"
        assert "<h3>time trial · sport</h3>" in t and "<b>race lap</b>: the best lap in a race" in t
        assert "1:02.346 M<" in t and "1:04.000<" in t, "a time driven changing gear by hand carries an M"
        assert "steve · vandal" in t
        assert "bad" not in t, "a nonsense lap is dropped"
        for label in ("wins", "podiums", "races", "distance raced"):
            assert f"<h3>{label}</h3>" in t, label
        assert "12.3 km" in t
        assert "playtime" not in t and "K/D" not in t
    run(tmp_path, fn)


def test_logout_needs_a_same_origin_post_and_sessions_can_be_ended_server_side(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        hdr = session_header("111")
        assert (await client.get("/_auth", headers=hdr)).status == 204
        r = await client.get("/logout", headers=hdr, allow_redirects=False)
        assert r.status == 200 and 'method="post"' in await r.text(), "GET must not log out"
        r = await client.post("/logout", headers={**hdr, "Origin": "https://evil.example"}, allow_redirects=False)
        assert r.status == 403
        r = await client.post("/logout", headers=hdr, allow_redirects=False)
        assert r.status == 302
        db.end_sessions("111")                                       # ./ops.sh players logout steve
        assert (await client.get("/_auth", headers=hdr)).status == 401, "an ended session still works"
        fresh = {"Cookie": f"{SESSION_COOKIE}={sessions.sign(SECRET, 'session', {'uid': '111', 'g': 1})}"}
        assert (await client.get("/_auth", headers=fresh)).status == 204
    run(tmp_path, fn)


def test_login_attempts_are_rate_limited_per_ip(tmp_path):
    async def fn(client, vel, discord, db, vport):
        codes = [(await client.get("/login", allow_redirects=False, headers={"X-Real-IP": "9.9.9.9"})).status
                 for _ in range(25)]
        assert codes[:20] == [302] * 20 and codes[-1] == 429
        r = await client.get("/login", allow_redirects=False, headers={"X-Real-IP": "8.8.8.8"})
        assert r.status == 302, "another IP is not affected"
    run(tmp_path, fn)


def test_connections_per_player_are_capped(tmp_path):
    from smpgate.bridge import MAX_PER_PLAYER

    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        socks = []
        for _ in range(MAX_PER_PLAYER):
            ws = await client.ws_connect("/connect", headers=session_header("111"))
            await ws.send_bytes(hs(intent=1) + mcproto.frame(b"\x00"))
            await ws.receive(timeout=5)
            socks.append(ws)
        try:
            await client.ws_connect("/connect", headers=session_header("111"))
            raise AssertionError("a 5th connection was accepted")
        except aiohttp.WSServerHandshakeError as e:
            assert e.status == 429
        for ws in socks:
            await ws.close()
        await asyncio.sleep(0.2)
        ws = await client.ws_connect("/connect", headers=session_header("111"))   # slots free again
        await ws.close()
    run(tmp_path, fn)


def test_a_connection_that_never_logs_in_is_closed(tmp_path, monkeypatch):
    from smpgate import bridge
    monkeypatch.setattr(bridge, "PREAMBLE_TIMEOUT", 0.5)

    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        ws = await client.ws_connect("/connect", headers=session_header("111"))
        await ws.send_bytes(hs())                          # handshake, then nothing (no Login Start)
        msg = await ws.receive(timeout=5)
        while msg.type == aiohttp.WSMsgType.BINARY:        # the fake Velocity greets every connection
            msg = await ws.receive(timeout=5)
        assert msg.type in (aiohttp.WSMsgType.CLOSE, aiohttp.WSMsgType.CLOSED) and ws.close_code == 1008
    run(tmp_path, fn)


def test_a_malformed_real_ip_header_doesnt_crash_the_bridge():
    from types import SimpleNamespace
    from smpgate.bridge import client_ip
    assert client_ip(SimpleNamespace(headers={"X-Real-IP": "not-an-ip"}, remote="10.0.0.7")) == "10.0.0.7"
    assert client_ip(SimpleNamespace(headers={"X-Real-IP": " 1.2.3.4 "}, remote=None)) == "1.2.3.4"
    assert client_ip(SimpleNamespace(headers={}, remote=None)) == "127.0.0.1"


def test_connect_status_explains_a_refusal(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        db.login("999", "leaver")
        ask = lambda h, p="/connect": client.get(f"/connect-status?path={p}", headers=h)
        assert await (await ask({})).json() == {"ok": False, "reason": "Your login ran out. Reload the page to log in again."}
        assert (await (await ask(session_header("111"))).json())["ok"] is True
        assert "not in the Discord" in (await (await ask(session_header("999"))).json())["reason"]
        db.set_banned("111", True)
        assert "banned" in (await (await ask(session_header("111"))).json())["reason"]
    run(tmp_path, fn)
