"""The REAL Discord client against a misbehaving Discord (slow, garbage, wrong shapes), and the revoker's resilience."""
import asyncio
import time

import aiohttp
import pytest
from aiohttp import web
from aiohttp.test_utils import TestServer

from smpgate import app as app_mod
from smpgate.discord import Discord, DiscordError

from test_e2e import FakeDiscord, make_cfg


async def with_discord(tmp_path, handler, fn, timeout=0.3, **cfg_kw):
    api = web.Application()
    api.router.add_route("*", "/{tail:.*}", handler)
    server = TestServer(api)
    await server.start_server()
    cfg = make_cfg(tmp_path, 1)
    object.__setattr__(cfg, "discord_api_base", str(server.make_url("")).rstrip("/"))
    for k, v in cfg_kw.items():
        object.__setattr__(cfg, k, v)
    async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=timeout)) as http:
        try:
            await fn(Discord(cfg, http))
        finally:
            await server.close()


async def slow(request):
    await asyncio.sleep(2)
    return web.json_response({})


@pytest.mark.parametrize("handler", [
    slow,
    lambda r: asyncio.sleep(0, web.json_response(["not", "a", "dict"])),
    lambda r: asyncio.sleep(0, web.Response(text="<html>cloudflare</html>", content_type="application/json")),
    lambda r: asyncio.sleep(0, web.json_response({"roles": "admin"})),
])
def test_member_lookup_failures_are_discord_errors(tmp_path, handler):
    async def fn(d):
        with pytest.raises(DiscordError):
            await d._fetch_member("111")
    asyncio.run(with_discord(tmp_path, handler, fn, required_role_id="r1"))


@pytest.mark.parametrize("handler", [
    slow,
    lambda r: asyncio.sleep(0, web.json_response(["x"])),
    lambda r: asyncio.sleep(0, web.json_response({"access_token": {"nested": 1}})),
])
def test_code_exchange_failures_are_discord_errors(tmp_path, handler):
    async def fn(d):
        with pytest.raises(DiscordError):
            await d.exchange_code("code")
    asyncio.run(with_discord(tmp_path, handler, fn))


def test_timeout_falls_back_to_cached_membership(tmp_path):
    calls = {"n": 0}

    async def handler(request):
        calls["n"] += 1
        if calls["n"] == 1:
            return web.json_response({"roles": []})
        await asyncio.sleep(2)
        return web.json_response({})

    async def fn(d):
        assert await d.is_member("111") is True
        assert await d.is_member("111", force=True) is True   # Discord timed out: the grace period applies
    asyncio.run(with_discord(tmp_path, handler, fn, member_grace_seconds=3600))


class Boom:
    def get(self, pid):
        raise RuntimeError("db exploded")


class Closer:
    def __init__(self):
        self.closed = False

    async def kill(self, reason):
        self.closed = True


def test_revocation_round_survives_errors_and_still_kicks_others(tmp_path):
    from smpgate.db import DB

    async def go():
        app = app_mod.create_app(make_cfg(tmp_path, 1), discord=FakeDiscord(), db=DB(str(tmp_path / "g.db")))
        app["discord"] = FakeDiscord()          # normally set at startup
        app["db"].login("111", "steve")
        app["db"].login("999", "leaver")          # not in FakeDiscord.members
        good, gone, voice = Closer(), Closer(), Closer()
        app["conns"] = {"111": {good}, "999": {gone}}
        app["voice_conns"] = {"999": {voice}}
        await app_mod.revocation_round(app)
        assert not good.closed and gone.closed and voice.closed
        app["db"] = Boom()
        await app_mod.revocation_round(app)     # must not raise
    asyncio.run(go())


def test_dead_revoker_restarts_and_healthz_reports_problems(tmp_path, monkeypatch):
    runs = {"n": 0}
    real_loop = app_mod.revocation_loop

    async def flaky_loop(app):
        runs["n"] += 1
        if runs["n"] == 1:
            raise RuntimeError("boom")             # the first loop dies outright
        await real_loop(app)
    monkeypatch.setattr(app_mod, "revocation_loop", flaky_loop)

    async def go():
        app = app_mod.create_app(make_cfg(tmp_path, 1), discord=FakeDiscord())
        assert app_mod.revoker_problem(app) == "revoker dead"
        app_mod.start_revoker(app)
        first = app["revoker_state"]["task"]
        await asyncio.sleep(0.05)
        assert first.done() and runs["n"] == 2, "a dead loop is restarted"
        assert app["revoker_state"]["task"] is not first and app_mod.revoker_problem(app) is None
        assert app_mod.revoker_problem(app, now=time.monotonic() + 10_000) == "revoker stale"
        app["revoker_state"]["shutting_down"] = True
        last = app["revoker_state"]["task"]
        last.cancel()
        await asyncio.sleep(0.01)
        assert app["revoker_state"]["task"] is last and runs["n"] == 2, "a shutdown cancel is not restarted"
    asyncio.run(go())


def test_a_member_still_in_membership_screening_is_not_in(tmp_path):
    async def handler(request):
        return web.json_response({"user": {"id": "5"}, "roles": [], "pending": True})

    async def fn(d):
        assert await d.is_member("5", force=True) is False
    asyncio.run(with_discord(tmp_path, handler, fn))


def test_the_membership_cache_survives_a_restart_during_an_outage(tmp_path):
    """A gateway restart while Discord is down used to lock everyone out (the grace period needs a cached member)."""
    import time as _t

    async def up(request):
        return web.json_response({"user": {"id": "5"}, "roles": []})

    async def down(request):
        return web.Response(status=502)

    saved = {}

    async def first(d):
        assert await d.is_member("5", force=True)
        saved.update(d.dump())

    async def after_restart(d):
        assert d.load(saved) == 1
        assert await d.is_member("5", force=True), "a known member was locked out after the restart"
        with pytest.raises(DiscordError):
            await d.is_member("6", force=True)          # never seen: no grace
    asyncio.run(with_discord(tmp_path, up, first))
    asyncio.run(with_discord(tmp_path, down, after_restart))
    old = {"5": [True, _t.time() - 10 * 86400]}          # past the grace period: dropped
    async def stale(d):
        assert d.load(old) == 0
    asyncio.run(with_discord(tmp_path, down, stale))
