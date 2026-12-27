"""The plot server's front door (smpgate/plots.py): shut until PLOTS_LIVE, asleep until a member wants it, and the only thing
the gateway can do to that server is touch one file."""
import asyncio
import os
import re

import aiohttp
import pytest

from smpgate import plots
from smpgate.config import Config
from test_e2e import run, session_header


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


def door(client, tmp_path, port=1, live=True):
    cfg = client.app["cfg"]
    cfg.plots_live, cfg.plots_server, cfg.plots_port, cfg.plots_wake = live, "127.0.0.1", port, str(tmp_path / "wake")
    client.app["plots"] = plots.Door(cfg)
    return client.app["plots"], tmp_path / "wake"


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
        assert not wake.exists()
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
        assert not wake.exists(), "asking nginx's question wakes nobody"
        r = await client.get("/plots-wait", headers=me)
        t = await r.text()
        assert r.status == 200 and "Waking up the plots" in t and 'src="/brand/plots.js"' in t
        assert "connect-src 'self'" in r.headers["Content-Security-Policy"] and "script-src 'self'" in r.headers["Content-Security-Policy"]
        assert wake.exists() and wake.read_bytes() == b""
        os.utime(wake, (5, 5))
        now[0] += 20
        j = await (await client.get("/plots-status", headers=me)).json()
        assert j == {"up": False, "seconds": 20, "usual": None, "late": False}
        assert wake.stat().st_mtime > 5, "every question rings again"
        for _ in range(9):
            now[0] += 19
            j = await (await client.get("/plots-status", headers=me)).json()
        assert j["late"] is True and j["seconds"] == 191
        mc.ready = True
        now[0] += 3
        os.utime(wake, (5, 5))
        assert (await (await client.get("/plots-status", headers=me)).json()) == {"up": True}
        assert wake.stat().st_mtime == 5, "it is up: no more ringing"
        assert (await client.get("/_auth", headers=area("111", "plots-page"))).status == 204
        assert d.usual == 194
        js = await client.get("/brand/plots.js")
        assert js.status == 200 and "location.replace(\"/plots/\")" in await js.text()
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
        assert not wake.exists()
    run(tmp_path, fn)


def test_an_old_tab_that_reconnects_wakes_it_too(tmp_path):
    async def fn(client, vel, discord, db, vport):
        db.login("111", "steve")
        _, wake = door(client, tmp_path)
        with pytest.raises(aiohttp.WSServerHandshakeError) as e:
            await client.ws_connect("/connect/plots", headers=session_header("111"))
        assert e.value.status == 503 and wake.exists()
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
    d = plots.Door(SimpleNamespace(plots_server="x", plots_port=1, plots_wake=""), now=lambda: now[0])
    assert d.want() == 0
    now[0] = 10
    assert d.want() == 10
    now[0] = 100
    assert d.want() == 0


def test_the_gateway_only_touches_the_file():
    """No Docker, no words in the file, nothing taken from the request."""
    src = open(plots.__file__, encoding="utf-8").read()
    code = re.sub(r'""".*?"""|#[^\n]*', "", src, flags=re.S)
    assert "docker" not in code.lower() and "subprocess" not in code and "write_" not in code and "open(" not in code.replace("open_connection(", "")
    assert code.count("self.wake") == 4


@pytest.mark.parametrize("value,live", [(None, False), ("0", False), ("", False), ("1", True), ("true", True)])
def test_plots_live_comes_from_the_env_off_by_default(monkeypatch, value, live):
    for k, v in {"PUBLIC_URL": "https://play.example:8443", "SESSION_SECRET": "s" * 40, "DISCORD_CLIENT_ID": "1",
                 "DISCORD_CLIENT_SECRET": "x", "DISCORD_BOT_TOKEN": "t", "GUILD_ID": "2"}.items():
        monkeypatch.setenv(k, v)
    monkeypatch.delenv("PLOTS_LIVE", raising=False)
    if value is not None:
        monkeypatch.setenv("PLOTS_LIVE", value)
    assert Config.from_env().plots_live is live
