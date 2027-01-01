"""The plot server's front door (smpgate/plots.py): shut until PLOTS_LIVE, asleep until a member wants it, and the only thing
the gateway can do to that server is ring its bell (plots/bell.py)."""
import asyncio
import importlib.util
import os
import re
import socket
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

import aiohttp
import pytest

from smpgate import plots
from smpgate.config import Config
from test_e2e import run, session_header

_spec = importlib.util.spec_from_file_location("bell", Path(__file__).resolve().parents[2] / "plots/bell.py")
bell = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(bell)


class Mc:
    """A server that answers the server-list ping, or only opens the port (Paper while it still loads)."""
    def __init__(self, ready=True):
        self.ready, self.server, self.asked = ready, None, 0

    async def start(self):
        async def handle(reader, writer):
            await reader.read(100)
            self.asked += 1
            if self.ready:
                writer.write(b"\x05\x00\x03{}!")
                await writer.drain()
            else:
                await asyncio.sleep(5)
            writer.close()
        self.server = await asyncio.start_server(handle, "127.0.0.1", 0)
        return self.server.sockets[0].getsockname()[1]


SECRET = "the secret of this one sleeper"


class Sleeper:
    """A sleeping server's real bell (plots/bell.py): the file it touches, and the line run.sh would have written."""
    def __init__(self, folder, name):
        self.file, self.line = folder / f"{name}-wake", folder / f"{name}-state"
        self.file.touch()
        self.says("asleep 1 ")
        self.still()
        self.server = bell.Server(("127.0.0.1", 0), bell.handler(SECRET, str(self.file), str(self.line)))
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}"
        threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()

    def says(self, line):
        self.line.write_text(line + "\n")

    def still(self):
        os.utime(self.file, (5, 5))

    def rung(self):
        return self.file.stat().st_mtime > 5


def door(client, tmp_path, port=1, live=True, name="plots"):
    cfg, z = client.app["cfg"], Sleeper(tmp_path, name)
    for k, v in (("live", live), ("server", "127.0.0.1"), ("port", port), ("bell", z.url), ("secret", SECRET)):
        setattr(cfg, f"{name}_{k}", v)
    client.app[name] = plots.Door(cfg, name=name)
    return client.app[name], z


def area(uid, name):
    return {**session_header(uid), "X-SMP-Area": name}


def test_shut_until_plots_live_and_nothing_wakes_it(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        assert client.app["cfg"].plots_live is False
        _, wake = door(client, tmp_path, live=False)
        for a in ("plots", "plots-page"):
            assert (await client.get("/_auth", headers=area("111", a))).status == 403
            assert (await client.get("/_auth", headers={"X-SMP-Area": a})).status == 401
        r = await client.get("/plots-wait", headers=session_header("111"))
        assert r.status == 404 and "aren't open yet" in (await r.text()).replace("&#x27;", "'")
        assert (await client.get("/plots-status", headers=session_header("111"))).status == 403
        with pytest.raises(aiohttp.WSServerHandshakeError) as e:
            await client.ws_connect("/connect/plots", headers=session_header("111"))
        assert e.value.status == 403
        assert not wake.rung()
        assert (await client.get("/_auth", headers=session_header("111"))).status == 204
    run(tmp_path, fn)


def test_a_member_wakes_it_and_gets_in_once_it_answers(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        mc = Mc(ready=False)
        d, wake = door(client, tmp_path, await mc.start())
        now = [1000.0]
        d.now = lambda: now[0]
        me = session_header("111")
        assert (await client.get("/_auth", headers=area("111", "plots-page"))).status == 403, "an open port isn't enough"
        assert (await client.get("/_auth", headers=area("111", "plots"))).status == 204, "its files are there all the time"
        assert not wake.rung(), "asking nginx's question wakes nobody"
        r = await client.get("/plots-wait", headers=me)
        t = await r.text()
        assert r.status == 200 and "Waking up the plots" in t and 'src="/brand/plots.js"' in t
        assert "connect-src 'self'" in r.headers["Content-Security-Policy"] and "script-src 'self'" in r.headers["Content-Security-Policy"]
        assert wake.rung() and wake.file.read_bytes() == b""
        wake.still()
        d._rung = -1e9
        now[0] += 20
        j = await (await client.get("/plots-status", headers=me)).json()
        assert j == {"up": False, "seconds": 20, "usual": None, "late": False}
        assert wake.rung(), "every question rings again"
        for _ in range(9):
            now[0] += 19
            j = await (await client.get("/plots-status", headers=me)).json()
        assert j["late"] is True and j["seconds"] == 191
        mc.ready = True
        now[0] += 3
        wake.still()
        assert (await (await client.get("/plots-status", headers=me)).json()) == {"up": True}
        assert not wake.rung(), "it is up: no more ringing"
        assert (await client.get("/_auth", headers=area("111", "plots-page"))).status == 204
        assert d.usual == 194
        js = await client.get("/brand/plots.js")
        assert js.status == 200 and 'location.replace("/" + place + "/")' in await js.text() and 'data-place="plots"' in t
        assert (await client.get("/brand/check.js")).status == 200
    run(tmp_path, fn)


def test_outsiders_wake_nothing(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("999", "rando")                       # not in the Discord any more
        db.login("222", "bad")
        db.set_banned("222", True)
        _, wake = door(client, tmp_path)
        for h in ({}, session_header("999"), session_header("222")):
            r = await client.get("/plots-wait", headers=h, allow_redirects=False)
            assert r.status == 302 and r.headers["Location"] == "/"
            assert (await client.get("/plots-status", headers=h)).status == 403
            assert (await client.get("/_auth", headers={**h, "X-SMP-Area": "plots-page"})).status == 401
        with pytest.raises(aiohttp.WSServerHandshakeError):
            await client.ws_connect("/connect/plots", headers=session_header("999"))
        assert not wake.rung()
    run(tmp_path, fn)


def test_an_old_tab_that_reconnects_wakes_it_too(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        _, wake = door(client, tmp_path)
        with pytest.raises(aiohttp.WSServerHandshakeError) as e:
            await client.ws_connect("/connect/plots", headers=session_header("111"))
        assert e.value.status == 503 and wake.rung()
    run(tmp_path, fn)


def test_many_waiting_ask_the_server_once(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        mc = Mc()
        door(client, tmp_path, await mc.start())
        got = await asyncio.gather(*(client.get("/plots-status", headers=session_header("111")) for _ in range(20)))
        assert {(await r.json())["up"] for r in got} == {True} and mc.asked == 1
    run(tmp_path, fn)


def test_a_new_wait_after_a_pause_starts_at_zero(tmp_path):
    now = [0.0]
    from types import SimpleNamespace
    d = plots.Door(SimpleNamespace(plots_server="x", plots_port=1, plots_bell=""), now=lambda: now[0])
    assert asyncio.run(d.want()) == 0
    now[0] = 10
    assert asyncio.run(d.want()) == 10
    now[0] = 100
    assert asyncio.run(d.want()) == 0


def test_the_gateway_only_rings_the_bell():
    """No Docker, no files, nothing taken from the request: one address from the settings, two fixed words."""
    src = open(plots.__file__, encoding="utf-8").read()
    code = re.sub(r'""".*?"""|#[^\n]*', "", src, flags=re.S)
    assert "docker" not in code.lower() and "subprocess" not in code and "write_" not in code and "open(" not in code.replace("open_connection(", "")
    assert code.count("s.request(") == 1 and code.count("ask_bell(") == 3 and code.count('"/wake"') == 1 and code.count('"/state"') == 1


def test_the_bell_knows_the_gateway_and_two_words(tmp_path):
    z = Sleeper(tmp_path, "plots")

    def ask(method, path, secret=SECRET, body=None):
        q = urllib.request.Request(z.url + path, data=body, method=method, headers={} if secret is None else {"X-SMP-Secret": secret})
        try:
            with urllib.request.urlopen(q, timeout=5) as r:
                return r.status, r.read().decode()
        except urllib.error.HTTPError as e:
            return e.code, e.read().decode()
    for secret in (None, "", "wrong", SECRET[:-1], SECRET + "x", "\u00e9" * 20):
        for method, path in (("POST", "/wake"), ("GET", "/state"), ("GET", "/nothing")):
            assert ask(method, path, secret) == (403, "no\n"), "a stranger hears the same whatever it asks"
    for method, path in (("GET", "/wake"), ("POST", "/state"), ("GET", "/"), ("GET", "/../state"), ("POST", "/wake?x"), ("GET", "/etc/passwd")):
        assert ask(method, path)[0] == 404
    assert ask("DELETE", "/wake")[0] == 501 and not z.rung()
    assert ask("GET", "/state") == (200, "asleep 1\n") and not z.rung(), "asking wakes nobody"
    assert ask("POST", "/wake", body=b"x" * 50) == (200, "asleep 1\n") and z.rung() and z.file.read_bytes() == b""
    z.says("running " + "y" * 5000)
    assert len(ask("GET", "/state")[1]) <= 301
    z.line.unlink()
    assert ask("GET", "/state") == (500, "FileNotFoundError\n")


def test_callers_who_say_nothing_dont_keep_the_gateway_out(tmp_path):
    z = Sleeper(tmp_path, "plots")
    mute = [socket.create_connection(z.server.server_address) for _ in range(40)]
    time.sleep(0.3)
    assert threading.active_count() < 40
    time.sleep(3.2)                                  # they get three seconds
    assert asyncio.run(plots.ask_bell(z.url, SECRET)) == "asleep 1"
    for m in mute:
        m.close()


def test_twenty_waiting_players_are_one_ring(tmp_path, monkeypatch):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        d, z = door(client, tmp_path)
        rings, real = [], plots.ask_bell

        async def count(*a, **k):
            rings.append(a)
            return await real(*a, **k)
        monkeypatch.setattr(plots, "ask_bell", count)
        await asyncio.gather(*(client.get("/plots-status", headers=session_header("111")) for _ in range(20)))
        assert len(rings) == 1 and z.rung()
    run(tmp_path, fn)


def test_a_sleeper_that_is_gone_is_a_wait_and_rings_again_when_it_is_back(tmp_path):
    """Its computer is off, or it is being moved: the page waits as ever, and the next question after it is back wakes it."""
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        d, z = door(client, tmp_path)
        url, d.bell = d.bell, "http://127.0.0.1:1"
        d.said = "full 1 old news"
        r = await (await client.get("/plots-status", headers=session_header("111"))).json()
        assert r["up"] is False and "full" not in r and not z.rung()
        d.bell, d._rung = url, -1e9
        await client.get("/plots-status", headers=session_header("111"))
        assert z.rung()
    run(tmp_path, fn)


@pytest.mark.parametrize("value,live", [(None, False), ("0", False), ("", False), ("1", True), ("true", True)])
def test_plots_live_comes_from_the_env_off_by_default(monkeypatch, value, live):
    for k, v in {"PUBLIC_URL": "https://play.example:8443", "SESSION_SECRET": "s" * 40, "DISCORD_CLIENT_ID": "1",
                 "DISCORD_CLIENT_SECRET": "x", "DISCORD_BOT_TOKEN": "t", "GUILD_ID": "2"}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("PLOTS_LIVE", raising=False)
    if value is not None:
        monkeypatch.setenv("PLOTS_LIVE", value)
    assert Config.from_env().plots_live is live


# ---------------------------------------------------------------- Brawl sleeps the same way, behind its own switch
def brawl_door(client, tmp_path, port=1, live=True):
    return door(client, tmp_path, port, live, "brawl")[1]


def test_brawl_is_shut_until_brawl_live_even_with_the_plots_open(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        door(client, tmp_path)
        wake, me = brawl_door(client, tmp_path, live=False), session_header("111")
        for a in ("brawl", "brawl-page"):
            assert (await client.get("/_auth", headers=area("111", a))).status == 403
        r = await client.get("/brawl-wait", headers=me)
        assert r.status == 404 and "Brawl isn't open yet" in (await r.text()).replace("&#x27;", "'")
        assert (await client.get("/brawl-status", headers=me)).status == 403
        with pytest.raises(aiohttp.WSServerHandshakeError) as e:
            await client.ws_connect("/connect/brawl", headers=me)
        assert e.value.status == 403 and not wake.rung()
    run(tmp_path, fn)


def test_a_member_wakes_brawl_and_only_brawl(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        mc = Mc(ready=False)
        _, plots_wake = door(client, tmp_path)
        wake, me = brawl_door(client, tmp_path, await mc.start()), session_header("111")
        assert (await client.get("/_auth", headers=area("111", "brawl-page"))).status == 403
        assert (await client.get("/_auth", headers=area("111", "brawl"))).status == 204
        r = await client.get("/brawl-wait", headers=me)
        t = await r.text()
        assert r.status == 200 and "Waking up Brawl" in t and 'data-place="brawl"' in t and "pick a fighter" in t
        assert wake.rung() and not plots_wake.rung()
        assert (await (await client.get("/brawl-status", headers=me)).json())["up"] is False
        with pytest.raises(aiohttp.WSServerHandshakeError) as e:
            await client.ws_connect("/connect/brawl", headers=me)
        assert e.value.status == 503
        mc.ready = True
        client.app["brawl"]._asked = -1e9
        assert (await (await client.get("/brawl-status", headers=me)).json()) == {"up": True}
        assert (await client.get("/_auth", headers=area("111", "brawl-page"))).status == 204
        assert (await client.get("/_auth", headers=area("111", "plots-page"))).status == 403, "the plots still sleep"
        db.login("999", "rando")
        assert (await client.get("/brawl-status", headers=session_header("999"))).status == 403
    run(tmp_path, fn)


def test_a_full_computer_is_said_and_is_not_a_fault(tmp_path):
    """run.sh doesn't start a sleeper with too little memory left: the page says why, never "isn't waking up", and keeps asking."""
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        me, now = session_header("111"), [1000.0]
        wake = brawl_door(client, tmp_path)
        client.app["brawl"].now = lambda: now[0]
        assert "The computer is full right now" in await (await client.get("/brawl-wait", headers=me)).text()

        async def ask():
            return await (await client.get("/brawl-status", headers=me)).json()
        assert "full" not in await ask(), "it only sleeps"
        wake.says("full 1 2100 MB free, a start needs 2500")
        for _ in range(12):
            now[0] += 20
            wake.still()
            assert await ask() == {"up": False, "seconds": 0, "usual": None, "late": False, "full": True}
            assert wake.rung(), "it keeps ringing"
        wake.says("starting 1 ")
        now[0] += 20
        assert await ask() == {"up": False, "seconds": 20, "usual": None, "late": False}, "counted from when there was room"
    run(tmp_path, fn)
