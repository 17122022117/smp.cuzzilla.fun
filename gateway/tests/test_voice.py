"""Proximity voice relay (smpgate/voice.py): range rules (pure) and the real WebSocket path."""
import asyncio
import json

import aiohttp
from aiohttp.test_utils import TestClient, TestServer

from smpgate.app import create_app
from smpgate.voice import MAX_FRAMES_PER_SEC, MAX_PAYLOAD, RANGE, RangeIndex, Relay
from test_e2e import ORIGIN, FakeDiscord, make_cfg, session_header

VSECRET = "v" * 40


def pos(name, x, z=0.0, world="world", mode="SURVIVAL", y=64.0):
    return {"name": name, "world": world, "x": x, "y": y, "z": z, "mode": mode}


# ---------------------------------------------------------------- range rules (pure)
def test_range_world_hysteresis_and_staleness():
    r = RangeIndex()
    r.update([pos("a", 0), pos("b", 40), pos("c", 100), pos("d", 10, world="world_nether")], now=0)
    assert r.listeners("a", ["a", "b", "c", "d"], 0) == ["b"]          # c too far, d other world, never yourself
    r.update([pos("b", RANGE + 2)], now=1)                               # just outside, but was near: kept
    assert r.listeners("a", ["b"], 1) == ["b"]
    r.update([pos("b", RANGE + 5)], now=2)                               # past the hysteresis: dropped
    assert r.listeners("a", ["b"], 2) == []
    r.update([pos("b", RANGE + 2)], now=3)                               # coming back needs the real range
    assert r.listeners("a", ["b"], 3) == []
    assert r.listeners("a", ["b"], 10) == []                             # a's position is stale: nobody


def test_spectators_hear_but_only_spectators_hear_them():
    r = RangeIndex()
    r.update([pos("spec", 0, mode="spectator"), pos("p", 5), pos("spec2", 3, mode="SPECTATOR")], now=0)
    assert r.listeners("p", ["spec", "spec2"], 0) == ["spec2", "spec"]  # nearest first
    assert r.listeners("spec", ["p", "spec2"], 0) == ["spec2"]


def test_bad_position_rows_are_ignored():
    r = RangeIndex()
    r.update([{"name": "x"}, {"name": "y", "world": "w", "x": "nope", "y": 0, "z": 0}, pos("ok", 1)], now=0)
    assert set(r.pos) == {"ok"}


class FakeWS:
    closed = False

    def __init__(self):
        self.bytes, self.text = [], []

    async def send_bytes(self, b):
        self.bytes.append(b)

    async def send_str(self, s):
        self.text.append(s)

    async def close(self, **_):
        self.closed = True


async def flush():
    for _ in range(5):                     # let the per-listener writer tasks run
        await asyncio.sleep(0)


def frame(payload=b"\x11" * 60, codec=1, seq=7):
    return b"\x01" + bytes([codec]) + seq.to_bytes(2, "big") + payload


def test_relay_validates_states_limits_and_caps():
    from smpgate.voice import Peer
    t = [0.0]
    relay = Relay(clock=lambda: t[0])

    async def go():
        a, b, c = (Peer(n, FakeWS()) for n in "abc")
        for p in (a, b, c):
            await relay.add(p)
        relay.index.update([pos("a", 0), pos("b", 5), pos("c", 200)], 0)
        for p in (b, c):
            await relay.set_state(p.name, "idle")                       # the client says its state on connect
        await relay.set_state("a", "talking")
        await flush()
        b.ws.text.clear()
        await relay.set_state("a", "idle")
        assert await relay.send_audio("a", frame()) == 0               # not showing as talking: not heard
        await relay.set_state("a", "talking")
        assert await relay.send_audio("a", frame()) == 1               # only b
        await flush()
        assert b.ws.bytes[-1] == b"\x01\x01a" + frame()[1:]             # speaker's name added, codec/seq kept
        assert [json.loads(m)["s"] for m in b.ws.text] == ["idle", "talking"]   # each change once
        assert not c.ws.text, "far players don't even see the state"
        for bad in (b"", b"\x02\x01\x00\x00x", frame(codec=9), frame(payload=b"x" * (MAX_PAYLOAD + 1))):
            assert await relay.send_audio("a", bad) == 0
        await relay.set_state("b", "deafened")
        assert await relay.send_audio("a", frame()) == 0                # a deafened listener gets nothing
        await relay.set_state("b", "off")
        assert await relay.send_audio("a", frame()) == 0                # voice off: can't listen hidden either
        await relay.set_state("b", "idle")
        await relay.set_state("a", "muted")
        assert await relay.send_audio("a", frame()) == 0                # muted speakers send nothing
        await relay.set_state("a", "talking")
        await relay.set_state("a", "bogus")
        assert relay.peers["a"].state == "talking"
        t[0] = 0.5
        sent = sum([await relay.send_audio("a", frame()) for _ in range(MAX_FRAMES_PER_SEC + 20)])
        assert sent <= MAX_FRAMES_PER_SEC                               # flood capped
        a2 = Peer("a", FakeWS())
        await relay.add(a2)                                             # a second tab replaces the first
        assert a.ws.closed and relay.peers["a"] is a2
        relay.remove(a)                                                 # the old socket's cleanup can't remove the new one
        assert relay.peers["a"] is a2
    asyncio.run(go())


# ---------------------------------------------------------------- the real WebSocket path
def test_voice_end_to_end_only_near_players_and_only_with_the_secret(tmp_path):
    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret = VSECRET
        discord = FakeDiscord()
        discord.members |= {"111", "222", "333"}
        app = create_app(cfg, discord=discord)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            db = app["db"]
            from smpgate.bridge import Conn
            for uid, name in (("111", "alice"), ("222", "bob"), ("333", "carol")):
                db.login(uid, name)
                app["conns"][uid] = {Conn(FakeWS(), name, "smp")}    # in the game on the smp
            # positions: only with the secret, never through nginx (X-Real-IP present)
            body = {"players": [pos("alice", 0), pos("bob", 10), pos("carol", 300)]}
            assert (await client.post("/internal/voice/positions", json=body)).status == 403
            assert (await client.post("/internal/voice/positions", json=body,
                                      headers={"X-SMP-Secret": VSECRET, "X-Real-IP": "1.2.3.4"})).status == 404
            assert (await client.post("/internal/voice/positions", json={"players": "x"},
                                      headers={"X-SMP-Secret": VSECRET})).status == 400
            assert (await client.post("/internal/voice/positions", json=body,
                                      headers={"X-SMP-Secret": VSECRET})).status == 200
            try:
                await client.ws_connect("/voice", headers={"Origin": ORIGIN})
                raise AssertionError("no login must fail")
            except aiohttp.WSServerHandshakeError as e:
                assert e.status == 401
            wa = await client.ws_connect("/voice", headers=session_header("111"))
            wb = await client.ws_connect("/voice", headers=session_header("222"))
            wc = await client.ws_connect("/voice", headers=session_header("333"))
            for w, me in ((wa, "alice"), (wb, "bob"), (wc, "carol")):
                hello = json.loads((await w.receive(timeout=5)).data)
                assert hello == {"t": "hello", "you": me, "range": RANGE}      # identity from the session
            for w in (wb, wc):
                await w.send_str(json.dumps({"t": "state", "s": "idle"}))
            await asyncio.sleep(0.1)
            await wa.send_str(json.dumps({"t": "state", "s": "talking"}))
            assert json.loads((await wb.receive(timeout=5)).data)["s"] == "talking"
            await wa.send_bytes(frame(b"hi" * 30))
            got = await wb.receive(timeout=5)
            assert got.type == aiohttp.WSMsgType.BINARY and got.data == b"\x01\x05alice" + frame(b"hi" * 30)[1:]
            try:
                await wc.receive(timeout=0.5)
                raise AssertionError("carol is 300 blocks away and must hear nothing")
            except asyncio.TimeoutError:
                pass
            for w in (wa, wb, wc):
                await w.close()
        finally:
            await client.close()
    asyncio.run(go())


def test_name_tag_marks_follow_the_voice():
    """smp-polish puts a mic in the name tag from Relay.tags (answer to its positions post)."""
    from smpgate.voice import TAG_TALK_HOLD, Peer
    t = [0.0]
    relay = Relay(clock=lambda: t[0])

    async def go():
        a, b, c, d = (Peer(n, FakeWS()) for n in "abcd")
        for p in (a, b, c, d):
            await relay.add(p)
        relay.index.update([pos("a", 0), pos("b", 5), pos("c", 6), pos("d", 7)], 0)
        await relay.set_state("a", "talking")
        await relay.set_state("b", "muted")
        await relay.set_state("c", "deafened")
        await relay.set_state("d", "idle")
        assert relay.tags("abcd") == {"b": "muted", "c": "muted"}     # "talking" with no audio yet: no mic
        assert await relay.send_audio("a", frame()) == 2                # b, d (c is deafened)
        assert relay.tags("abcd") == {"a": "talking", "b": "muted", "c": "muted"}
        assert relay.tags("bx") == {"b": "muted"}                       # only the names asked about (that server's)
        t[0] = TAG_TALK_HOLD + 0.01
        assert "a" not in relay.tags("a"), "a silent held push-to-talk drops the mic"
        relay.remove(b)
        assert "b" not in relay.tags("b")
    asyncio.run(go())


def test_the_finale_signal_reaches_the_smp_players_only_and_expires():
    """Reviews GW-9 / EVENTS-9: the season's finale is the smp's; arena / Season 0 players hear none of it, and a
    low signal the smp stops reporting goes back to clear."""
    from smpgate.voice import Peer
    t = [0.0]
    relay = Relay(clock=lambda: t[0])

    async def go():
        a, b, k = Peer("a", FakeWS()), Peer("b", FakeWS()), Peer("k", FakeWS())
        for p in (a, b, k):
            await relay.add(p)
        relay.smp_players({"a", "b"})                                   # k is in the arena
        assert relay.set_signal(0.5) and not relay.set_signal(0.51)      # small moves aren't sent
        assert not relay.set_signal("nope") and relay.signal == 0.5
        assert relay.set_signal(0.0) and relay.set_signal(5)             # clamped to 1: clear again
        await flush()
        assert [json.loads(m)["v"] for m in a.ws.text] == [0.5, 0.0, 1.0] == [json.loads(m)["v"] for m in b.ws.text]
        assert k.ws.text == [], "the arena heard the finale"
        relay.set_signal(0.3)
        c = Peer("c", FakeWS())
        relay.smp_players({"a", "b", "c"})
        await relay.add(c)                                               # late joiner on the smp gets the current value
        await flush()
        assert {"t": "signal", "v": 0.3} in [json.loads(m) for m in c.ws.text]
        relay.smp_players({"a", "c"})                                    # b hopped to the arena: clear for b
        await flush()
        assert json.loads(b.ws.text[-1]) == {"t": "signal", "v": 1.0}
        t[0] = 10.0
        assert not relay.expire_signal()                                 # recent: kept
        t[0] = 45.0
        assert relay.expire_signal() and relay.signal == 1.0             # the smp went quiet
        await flush()
        assert json.loads(a.ws.text[-1]) == {"t": "signal", "v": 1.0}
    asyncio.run(go())


def test_a_finale_preview_reaches_only_the_previewing_op():
    """Review EVENTS-14: an op previewing the finale gets their own signal; everyone else keeps the shared one, and the
    op goes back to it when the preview ends (or the smp goes quiet)."""
    from smpgate.voice import Peer
    t = [0.0]
    relay = Relay(clock=lambda: t[0])

    async def go():
        op, b = Peer("op", FakeWS()), Peer("b", FakeWS())
        for p in (op, b):
            await relay.add(p)
        relay.smp_players({"op", "b"})
        relay.set_signal(1.0)
        relay.set_previews({"op": 0.4, "ghost": 0.1, "b": "x"})          # only real smp names, only numbers
        relay.set_previews({"op": 0.41})                                 # a small move isn't sent
        relay.set_signal(0.8)                                            # a real fade: b gets it, op stays on the preview
        relay.set_previews({"op": 0.1})
        await flush()
        assert [json.loads(m)["v"] for m in op.ws.text] == [0.4, 0.1]
        assert [json.loads(m)["v"] for m in b.ws.text] == [0.8]
        relay.set_previews(None)                                         # preview over: back to the shared signal
        await flush()
        assert json.loads(op.ws.text[-1]) == {"t": "signal", "v": 0.8}
        relay.set_previews({"op": 0.2})
        t[0] = 45.0
        relay.expire_signal()                                            # the smp went quiet: the preview ends too
        await flush()
        assert relay.previews == {} and json.loads(op.ws.text[-1])["v"] == 1.0
    asyncio.run(go())


def test_state_spam_is_capped():
    from smpgate.voice import MAX_STATES_PER_SEC, Peer
    relay = Relay(clock=lambda: 5.0)

    async def go():
        a, b = Peer("a", FakeWS()), Peer("b", FakeWS())
        for p in (a, b):
            await relay.add(p)
        relay.index.update([pos("a", 0), pos("b", 5)], 5.0)
        for i in range(200):
            await relay.set_state("a", "talking" if i % 2 == 0 else "idle")
        assert len(b.ws.text) <= MAX_STATES_PER_SEC, len(b.ws.text)
    asyncio.run(go())


def test_voice_needs_current_discord_membership(tmp_path):
    async def go():
        cfg = make_cfg(tmp_path, 1)
        discord = FakeDiscord()
        app = create_app(cfg, discord=discord)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            app["db"].login("111", "alice")
            discord.members.discard("111")                        # left the Discord server, cookie still valid
            try:
                await client.ws_connect("/voice", headers=session_header("111"))
                raise AssertionError("a former member must not get a voice socket")
            except aiohttp.WSServerHandshakeError as e:
                assert e.status == 403
        finally:
            await client.close()
    asyncio.run(go())


class StuckWS(FakeWS):
    """A listener whose connection stopped reading: every send blocks."""
    def __init__(self):
        super().__init__()
        self.gate = asyncio.Event()

    async def send_bytes(self, b):
        await self.gate.wait()
        self.bytes.append(b)


def test_a_stuck_listener_never_blocks_anyone_else():
    from smpgate.voice import OUTBOX_AUDIO, Peer
    t = [0.0]
    relay = Relay(clock=lambda: t[0])

    async def go():
        a, stuck, b = Peer("a", FakeWS()), Peer("stuck", StuckWS()), Peer("b", FakeWS())
        for p in (a, stuck, b):
            await relay.add(p)
        relay.index.update([pos("a", 0), pos("stuck", 2), pos("b", 4)], 0)
        for p in (stuck, b):
            await relay.set_state(p.name, "idle")
        await relay.set_state("a", "talking")
        for i in range(60):
            t[0] = i * 0.02
            await asyncio.wait_for(relay.send_audio("a", frame(seq=i)), 0.5)   # would hang with direct sends
            await flush()
        assert len(b.ws.bytes) == 60, "the healthy listener missed audio"
        assert len(stuck.audio) <= OUTBOX_AUDIO and stuck.dropped > 0, "the stuck listener's queue grew unbounded"
        stuck.ws.gate.set()
        await flush()
        newest = int.from_bytes(stuck.ws.bytes[-1][-62:-60], "big")
        assert newest == 59, "after recovering it should get the newest audio, not stale backlog"
        for p in (a, stuck, b):
            relay.remove(p)
    asyncio.run(go())



def test_a_server_only_speaks_for_its_own_players_and_worlds_dont_mix(tmp_path):
    """museum/kitpvp have their own secrets: positions for a player who is on another server are dropped, and the same
    world name on two servers is two different places."""
    from smpgate.bridge import Conn

    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret, cfg.kitpvp_secret = VSECRET, "k" * 40
        app = create_app(cfg, discord=FakeDiscord())
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            app["conns"]["1"] = {Conn(FakeWS(), "alice", "smp")}
            app["conns"]["2"] = {Conn(FakeWS(), "bob", "kitpvp")}
            relay = app["voice"]
            spoof = {"players": [pos("alice", 0), pos("bob", 1)]}             # kitpvp claims alice is next to bob
            assert (await client.post("/internal/voice/positions", json=spoof,
                                      headers={"X-SMP-Secret": "k" * 40})).status == 200
            assert "alice" not in relay.index.pos, "the arena placed an smp player"
            assert relay.index.pos["bob"].world == "kitpvp:world"
            assert (await client.post("/internal/voice/positions", json={"players": [pos("alice", 0)]},
                                      headers={"X-SMP-Secret": VSECRET})).status == 200
            now = relay.clock()
            assert relay.index.listeners("alice", ["bob"], now) == [], "same coordinates, different servers"
            assert (await client.post("/internal/voice/positions", json=spoof,
                                      headers={"X-SMP-Secret": "nope"})).status == 403
        finally:
            await client.close()
    asyncio.run(go())


# ---------------------------------------------------------------- hand radios (owner 2026-12-21, smp-polish Radios)
def radio(name, x, tx=0, rx=(), world="smp:world", mode="SURVIVAL"):
    return {**pos(name, x, world=world, mode=mode), "rtx": tx, "rrx": list(rx)}


def test_radio_rows_are_made_safe():
    from smpgate.voice import radio_of
    assert radio_of({"rtx": 12, "rrx": [12, 3]}) == (12, frozenset({3, 12}))
    assert radio_of({}) == (0, frozenset())
    for bad in ({"rtx": 0}, {"rtx": 100}, {"rtx": -4}, {"rtx": "7"}, {"rtx": True}, {"rtx": 3.5}):
        assert radio_of(bad)[0] == 0, bad
    assert radio_of({"rrx": "12"}) == (0, frozenset())
    assert radio_of({"rrx": [1, 0, 100, "5", None, True, 99]}) == (0, frozenset({1, 99}))
    assert len(radio_of({"rrx": list(range(1, 60))})[1]) == 8           # a long list can't fan out without end


def test_radio_reaches_its_channel_anywhere_on_the_server_and_nobody_else():
    from smpgate.voice import Peer
    relay = Relay(clock=lambda: 0.0)

    async def go():
        names = ["a", "near", "far", "nether", "other", "spec", "deaf", "arena", "nocarry"]
        peers = {n: Peer(n, FakeWS()) for n in names}
        for p in peers.values():
            await relay.add(p)
            await relay.set_state(p.name, "idle")
        relay.index.update([
            radio("a", 0, tx=12, rx=[12]),
            radio("near", 5, rx=[12]),                                   # hears the real voice: no radio copy
            radio("far", 5000, rx=[3, 12]),                              # anywhere, any distance
            radio("nether", 10, rx=[12], world="smp:world_nether"),      # another dimension of the same server
            radio("other", 6000, rx=[13]),                               # another channel
            radio("spec", 7000, rx=[12], mode="SPECTATOR"),              # spectators are off the air
            radio("deaf", 8000, rx=[12]),
            radio("arena", 9000, rx=[12], world="kitpvp:world"),         # another server
            pos("nocarry", 9500, world="smp:world"),                     # no radio
        ], 0)
        await relay.set_state("deaf", "deafened")
        await relay.set_state("a", "talking")
        for p in peers.values():
            p.ws.bytes.clear()
        assert await relay.send_audio("a", frame()) == 3                 # near (voice) + far + nether (radio)
        await flush()
        assert peers["near"].ws.bytes == [b"\x01\x01a" + frame()[1:]]
        for n in ("far", "nether"):
            assert peers[n].ws.bytes == [b"\x02\x0c\x01a" + frame()[1:]], n   # radio frame: channel 12, name, codec...
        for n in ("other", "spec", "deaf", "arena", "nocarry"):
            assert peers[n].ws.bytes == [], n
        # a radio in the bag (no tx) sends nothing over the air: only near players hear them
        relay.index.update([radio("a", 0, tx=0, rx=[12])], 0)
        assert await relay.send_audio("a", frame()) == 1
        # a spectator holding a radio doesn't transmit
        relay.index.update([radio("a", 0, tx=12, rx=[12], mode="SPECTATOR")], 0)
        assert await relay.send_audio("a", frame()) == 0
    asyncio.run(go())


def test_radio_state_reaches_the_client_only_when_it_changes(tmp_path):
    from smpgate.bridge import Conn
    from smpgate.voice import Peer

    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret = VSECRET
        app = create_app(cfg, discord=FakeDiscord())
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            app["conns"]["1"] = {Conn(FakeWS(), "alice", "smp")}
            relay = app["voice"]
            alice = Peer("alice", FakeWS())
            await relay.add(alice)
            post = lambda row: client.post("/internal/voice/positions", json={"players": [row]},
                                           headers={"X-SMP-Secret": VSECRET})
            await post({**pos("alice", 0), "rtx": 7, "rrx": [7, 2]})
            await post({**pos("alice", 1), "rtx": 7, "rrx": [2, 7]})      # moved, same radios: nothing new
            await post(pos("alice", 2))                                   # put the radios away
            await flush()
            msgs = [json.loads(m) for m in alice.ws.text if '"radio"' in m]
            assert msgs == [{"t": "radio", "tx": 7, "rx": [2, 7]}, {"t": "radio", "tx": 0, "rx": []}]
        finally:
            await client.close()
    asyncio.run(go())


def test_walking_up_to_a_muted_player_tells_the_client(tmp_path):
    """The mic beside name tags (client SmpVoiceTags, owner 2026-12-23): bob muted while far from alice; when he comes
    near, alice's client is told (once), and again after they drift apart and meet anew."""
    from smpgate.bridge import Conn
    from smpgate.voice import Peer

    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret = VSECRET
        app = create_app(cfg, discord=FakeDiscord())
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            app["conns"]["1"] = {Conn(FakeWS(), "alice", "smp"), Conn(FakeWS(), "bob", "smp")}
            relay = app["voice"]
            alice, bob = Peer("alice", FakeWS()), Peer("bob", FakeWS())
            await relay.add(alice)
            await relay.add(bob)
            post = lambda bx: client.post("/internal/voice/positions", json={"players": [pos("alice", 0), pos("bob", bx)]},
                                          headers={"X-SMP-Secret": VSECRET})
            await post(500)
            await relay.set_state("bob", "muted")                         # far away: nobody to tell yet
            await flush()
            said = lambda: [json.loads(m) for m in alice.ws.text if '"state"' in m and '"bob"' in m]
            assert said() == []
            await post(10)                                                # near: alice learns it
            await post(11)                                                # nothing new: not again
            await flush()
            assert said() == [{"t": "state", "name": "bob", "s": "muted"}]
            await relay.set_state("bob", "deafened")                      # a change while near: set_state's own message
            await post(12)
            await flush()
            assert [m["s"] for m in said()] == ["muted", "deafened"]
            await post(500)                                               # apart, then back: told again
            await post(10)
            await flush()
            assert [m["s"] for m in said()] == ["muted", "deafened", "off", "deafened"]   # the mark cleared while apart
        finally:
            await client.close()
    asyncio.run(go())


def test_a_player_the_server_stops_listing_is_off_the_air_at_once(tmp_path):
    """Skeptic sr: smp-polish leaves dead players (and deathmatch players waiting to deploy) out of its positions post.
    Their last row used to stay good for STALE (3 s): someone who died kept hearing their radio channel and the people
    around their corpse from the death screen, and a listener who hopped to another server kept the season's channel
    until the row aged out. The server that owns a player's game connection speaks for them: not listed = not there."""
    from smpgate.bridge import Conn
    from smpgate.voice import Peer

    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret, cfg.kitpvp_secret = VSECRET, "k" * 40
        app = create_app(cfg, discord=FakeDiscord())
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            alice_conn = Conn(FakeWS(), "alice", "smp")
            app["conns"]["1"] = {alice_conn}
            app["conns"]["2"] = {Conn(FakeWS(), "bob", "smp")}
            app["conns"]["3"] = {Conn(FakeWS(), "carol", "smp")}
            relay = app["voice"]
            peers = {n: Peer(n, FakeWS()) for n in ("alice", "bob", "carol")}
            for p in peers.values():
                await relay.add(p)
                await relay.set_state(p.name, "idle")
            smp = lambda rows: client.post("/internal/voice/positions", json={"players": rows},
                                           headers={"X-SMP-Secret": VSECRET})
            bob = radio("bob", 5000, tx=9, rx=[9], world="world")
            carol = pos("carol", 3)                                       # stands next to alice, no radio
            await smp([radio("alice", 0, rx=[9], world="world"), bob, carol])
            await relay.set_state("bob", "talking")
            await relay.set_state("carol", "talking")
            assert await relay.send_audio("bob", frame()) == 1, "alive: alice hears channel 9"
            assert await relay.send_audio("carol", frame()) == 1, "alive: alice hears carol next to her"
            # alice dies: the very next post has no row for her
            await smp([bob, carol])
            assert await relay.send_audio("bob", frame()) == 0, "a dead player still got the radio"
            assert await relay.send_audio("carol", frame()) == 0, "a dead player still heard the people at their corpse"
            await flush()
            msgs = [json.loads(m) for m in peers["alice"].ws.text if '"radio"' in m]
            assert msgs[-1] == {"t": "radio", "tx": 0, "rx": []}, msgs
            # respawned, then hops to the arena mid-call: the arena speaks for her now and has no row yet
            await smp([radio("alice", 0, rx=[9], world="world"), bob, carol])
            assert await relay.send_audio("bob", frame()) == 1
            alice_conn.server = "kitpvp"
            await smp([radio("alice", 0, rx=[9], world="world"), bob, carol])   # the smp's last word about her: ignored
            assert (await client.post("/internal/voice/positions", json={"players": []},
                                      headers={"X-SMP-Secret": "k" * 40})).status == 200
            assert await relay.send_audio("bob", frame()) == 0, "the season's radio followed a player into the arena"
        finally:
            await client.close()
    asyncio.run(go())


def test_no_silent_ring_between_earshot_and_radio():
    """Skeptic sr: "in earshot = the real voice only" was decided by the relay's range (48 blocks, kept until 52), but
    the client fades the real voice to nothing at 48 (linear from 8) and it is under a tenth at 44. So a friend on the
    same channel 40-52 blocks away (the next room of a big base) got a voice frame they could not hear and no radio:
    the one place the radio did nothing. Beyond RADIO_NEAR the listener gets the radio INSTEAD of the faint voice
    (still never both: no echo), with hysteresis so the squelch doesn't chatter at the line."""
    from smpgate.voice import RADIO_NEAR, RADIO_NEAR_HYSTERESIS, Peer
    relay = Relay(clock=lambda: 0.0)

    async def go():
        names = ["a", "close", "mid", "edge", "walker", "plain"]
        peers = {n: Peer(n, FakeWS()) for n in names}
        for p in peers.values():
            await relay.add(p)
            await relay.set_state(p.name, "idle")
        await relay.set_state("a", "talking")

        async def say(rows):
            relay.index.update([radio("a", 0, tx=12, rx=[12])] + rows, 0)
            for p in peers.values():
                p.ws.bytes.clear()
            await relay.send_audio("a", frame())
            await flush()
            return {n: [f[0] for f in peers[n].ws.bytes] for n in names if n != "a"}

        got = await say([radio("close", 10, rx=[12]), radio("mid", 35, rx=[12]), radio("edge", 46, rx=[12]),
                         radio("walker", 47, rx=[12]), pos("plain", 40, world="smp:world")])
        assert got["close"] == [1], "next to the speaker: the real voice, no radio copy"
        assert got["mid"] == [2], f"35 blocks (voice at a third): the radio instead: {got}"
        assert got["edge"] == [2] and got["walker"] == [2], f"the edge of earshot got no radio: {got}"
        assert got["plain"] == [1], "no radio carried: the faint real voice as always"
        # walking off past the range while 'near' is kept by hysteresis (48-52): never silence
        got = await say([radio("walker", 51, rx=[12])])
        assert got["walker"] == [2], got
        # walking towards the speaker: radio until well inside, then the voice, and no chatter around the line
        got = await say([radio("walker", RADIO_NEAR + RADIO_NEAR_HYSTERESIS - 1, rx=[12])])
        assert got["walker"] == [2], "inside the hysteresis band: stays on the radio"
        got = await say([radio("walker", RADIO_NEAR - 1, rx=[12])])
        assert got["walker"] == [1], "close again: the real voice"
        got = await say([radio("walker", RADIO_NEAR + RADIO_NEAR_HYSTERESIS - 1, rx=[12])])
        assert got["walker"] == [1], "... and it stays the voice until past the band"
        got = await say([radio("walker", RADIO_NEAR + RADIO_NEAR_HYSTERESIS + 1, rx=[12])])
        assert got["walker"] == [2]
    asyncio.run(go())


def test_a_deeply_nested_control_message_does_not_end_the_socket(tmp_path, monkeypatch):
    """A text frame of 4000 '[' (hard-test phase, skeptic "sx"). The production image runs Python 3.12, whose JSON
    parser answers that with RecursionError, which is not a ValueError: the handler fell over (a traceback in the log
    per message, the sender's own voice socket closed). Newer Pythons raise JSONDecodeError, so the 3.12 answer is
    played here by hand when this interpreter doesn't give it."""
    import sys
    import smpgate.voice as voice
    deep = "[" * 4000
    real = json.loads
    try:
        real(deep)
        raises_recursion = False
    except RecursionError:
        raises_recursion = True
    except ValueError:
        raises_recursion = False

    def loads_312(s, *a, **k):
        if isinstance(s, str) and s.startswith("[" * 1500):
            raise RecursionError("maximum recursion depth exceeded while decoding a JSON array from a unicode string")
        return real(s, *a, **k)

    if not raises_recursion:
        monkeypatch.setattr(voice.json, "loads", loads_312)
    assert sys.version_info >= (3, 12)

    async def go():
        cfg = make_cfg(tmp_path, 1)
        cfg.voice_secret = VSECRET
        discord = FakeDiscord()
        discord.members |= {"111"}
        app = create_app(cfg, discord=discord)
        client = TestClient(TestServer(app))
        await client.start_server()
        try:
            app["db"].login("111", "alice")
            w = await client.ws_connect("/voice", headers=session_header("111"))
            assert real((await w.receive(timeout=5)).data)["t"] == "hello"
            await w.send_str(deep)
            await w.send_str('{"t": "state", "s": "muted"}')
            await asyncio.sleep(0.3)
            assert not w.closed and "alice" in app["voice"].peers, "the socket survived the nested message"
            assert app["voice"].peers["alice"].state == "muted", "and the next message was still read"
            await w.close()
        finally:
            await client.close()
    asyncio.run(go())
