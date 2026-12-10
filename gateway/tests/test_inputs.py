"""Input badges: POST /input (own session only) and the values handed back to smp-polish with the voice positions."""
import asyncio

from aiohttp.test_utils import TestClient, TestServer

from smpgate.app import create_app
from smpgate.inputs import MIN_GAP, Inputs
from test_e2e import ORIGIN, FakeDiscord, make_cfg, session_header
from test_voice import VSECRET, pos


def test_reports_are_rate_limited_and_only_known_modes_count():
    t = [100.0]
    ins = Inputs(clock=lambda: t[0])
    assert ins.report("1", "alice", "pad")
    assert not ins.report("1", "alice", "touch")              # too soon
    t[0] += MIN_GAP
    assert not ins.report("1", "alice", "wiimote")            # unknown mode
    assert ins.report("1", "alice", "touch")
    assert ins.report("2", "bob", "kbm")                      # per player
    assert ins.for_names(["alice", "bob", "carol"]) == {"alice": "touch", "bob": "kbm"}
    t[0] += 7 * 3600
    assert ins.for_names(["alice"]) == {}                     # stale reports are forgotten


def test_input_endpoint_and_positions_response(tmp_path):
    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret = VSECRET
        discord = FakeDiscord()
        discord.members |= {"111", "222"}
        app = create_app(cfg, discord=discord)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            db = app["db"]
            from smpgate.bridge import Conn
            from test_voice import FakeWS
            for uid, name in (("111", "alice"), ("222", "bob")):
                db.login(uid, name)
            app["conns"]["111"] = {Conn(FakeWS(), "alice", "smp")}
            app["conns"]["222"] = {Conn(FakeWS(), "bob", "kitpvp")}
            # no login / wrong origin / bad body
            assert (await client.post("/input", json={"mode": "pad"}, headers={"Origin": ORIGIN})).status == 401
            h = session_header("111")
            assert (await client.post("/input", json={"mode": "pad"},
                                      headers={**h, "Origin": "https://evil.example"})).status == 403
            assert (await client.post("/input", json={"mode": "jetpack"}, headers=h)).status == 400
            assert (await client.post("/input", data="x", headers=h)).status == 400
            assert (await client.post("/input", json={"mode": "pad", "pad": "x" * 400}, headers=h)).status == 413
            # the badge is the session's own name: there is no way to name another player
            assert (await client.post("/input", json={"mode": "pad", "name": "bob", "handlight": True}, headers=h)).status == 204
            assert (await client.post("/input", json={"mode": "touch"}, headers=h)).status == 429   # too soon
            assert (await client.post("/input", json={"mode": "touch"}, headers=session_header("222"))).status == 204
            # smp-polish gets the inputs of players on ITS server with each positions post
            r = await client.post("/internal/voice/positions", json={"players": [pos("alice", 0)]},
                                  headers={"X-SMP-Secret": VSECRET})
            assert r.status == 200
            assert (await r.json()) == {"inputs": {"alice": "pad"}, "handlight": ["alice"], "voice": {}}  # bob: kitpvp; nobody in voice
            # a banned player can't set one
            db.set_banned("111", True)
            assert (await client.post("/input", json={"mode": "kbm"}, headers=h)).status == 403
        finally:
            await client.close()
    asyncio.run(go())


def test_a_pack_with_handheld_light_is_remembered_per_player():
    t = [0.0]
    ins = Inputs(clock=lambda: t[0])
    assert ins.report("1", "alice", "kbm", handlight=True)
    t[0] += 3
    assert ins.report("2", "bob", "pad")
    assert ins.handlights(["alice", "bob"]) == ["alice"]
    t[0] += 3
    assert ins.report("1", "alice", "kbm", handlight=False)     # pack switched off (or to one without it)
    assert ins.handlights(["alice", "bob"]) == []
