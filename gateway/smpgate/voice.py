"""Proximity voice relay (docs/QOL3-PLAN.md package V).

The owner's ISP is strict about voice traffic, so there's no UDP/WebRTC: each logged-in member opens one WebSocket on
the existing TLS site (/voice) and sends Opus (or µ-law) frames; the gateway forwards each frame ONLY to players near the
speaker in the same world. Positions come from smp-polish (POST /internal/voice/positions, 5 Hz, shared secret), so the
range is enforced here: a modified client can't listen in from across the map, and nobody learns anyone's IP.

Wire format (binary frames; text frames are JSON control messages):
  client → gateway  audio:  0x01 codec(1) seq(2, big endian) payload(≤ MAX_PAYLOAD)
  gateway → client  audio:  0x01 name_len(1) name(utf-8) codec(1) seq(2) payload
  client → gateway  {"t": "state", "s": "talking"|"idle"|"muted"|"deafened"|"nomic"|"off"}
  gateway → client  {"t": "hello", "you": name, "range": R}, {"t": "state", "name": ..., "s": ...},
                    {"t": "signal", "v": 0..1} (the season finale's fading signal, smp-polish Finale; 1 = clear)
                    {"t": "radio", "tx": channel or 0, "rx": [channels]} (hand radios: what the server says you hold/carry)
  gateway → client  radio audio: 0x02 channel(1) name_len(1) name(utf-8) codec(1) seq(2) payload

Hand radios (owner 2026-12-21, smp-polish Radios): the positions post says per player which channel they talk on ("rtx",
the radio in their hand) and which they hear ("rrx", radios they carry). A talking speaker with a channel reaches every
listener on it on the same server, any world or distance, as a radio frame (the client plays it through a radio filter,
no distance falloff). Someone near enough to hear the speaker's own voice well (RADIO_NEAR) gets only that; nobody ever
gets both (no echo of the same words).
"""
from __future__ import annotations

import asyncio
import collections
import hmac
import json
import logging
import math
import time
from dataclasses import dataclass, field

from aiohttp import WSMsgType, web

log = logging.getLogger("smpgate.voice")

RANGE = 48.0            # blocks: heard within this ...
HYSTERESIS = 4.0        # ... and kept until RANGE + this (no flapping at the edge)
STALE = 3.0             # seconds without a position update = not in the world (left, limbo, loading)
MAX_PAYLOAD = 1200      # bytes per audio frame (Opus 20 ms ~60-120 B; µ-law 20 ms at 16 kHz = 320 B)
MAX_FRAMES_PER_SEC = 75  # 50 expected (20 ms frames) + slack
MAX_LISTENERS = 12
RADIO_NEAR = 24.0       # blocks: a listener on the speaker's channel this close hears the real voice (client gain
#                         still 0.6 there), further away the radio INSTEAD: the voice fades to nothing at RANGE, so
#                         "in earshot" by RANGE left a ring (about 40-52 blocks) where neither could be heard
RADIO_NEAR_HYSTERESIS = 4.0   # ... and back to the voice only once inside RADIO_NEAR again (no chatter at the line)
MAX_RADIO_LISTENERS = 40  # one channel's audience; the client caps what it carries (smp-polish RadioRules.MAX_LISTEN)
RADIO_CHANNELS = range(1, 100)
MAX_STATES_PER_SEC = 10  # talk-state changes a client may send (each one is relayed to everyone near)
STATES = {"talking", "idle", "muted", "deafened", "nomic", "off"}
CODECS = {1, 2}         # 1 = Opus 48 kHz mono, 2 = µ-law 16 kHz mono
OUTBOX_AUDIO = 25       # frames queued per listener (~0.5 s at 50/s); a slow listener loses its own oldest audio
OUTBOX_CONTROL = 64     # state messages queued per listener
NO_LISTEN = {"off", "deafened"}   # listeners in these states get no audio (and "off" ones can't listen hidden)
TAG_TALK_HOLD = 0.6     # seconds after the last frame a talker still shows the mic in their name tag (as the client icon did)


@dataclass
class Pos:
    world: str
    x: float
    y: float
    z: float
    mode: str
    at: float
    tx: int = 0                   # hand radio: the channel they talk on (0 = none)
    rx: frozenset = frozenset()   # channels they hear


def radio_of(p: dict) -> tuple[int, frozenset]:
    """A positions row's radio channels, made safe: an odd value means no radio, never an error or a wild channel."""
    tx = p.get("rtx", 0)
    tx = tx if isinstance(tx, int) and not isinstance(tx, bool) and tx in RADIO_CHANNELS else 0
    rx = p.get("rrx", [])
    chans = frozenset(c for c in rx[:8] if isinstance(c, int) and not isinstance(c, bool) and c in RADIO_CHANNELS) \
        if isinstance(rx, list) else frozenset()
    return tx, chans


def server_of(world: str) -> str:
    return world.split(":", 1)[0]


class RangeIndex:
    """Who hears whom. Pure (no I/O): fed positions, asked for listeners. Pairs inside the range stay "near" until
    they're more than RANGE + HYSTERESIS apart. Spectators hear everyone near them but only other spectators hear them
    (a spectator can't whisper to someone who can't see them)."""

    def __init__(self, rng: float = RANGE, hysteresis: float = HYSTERESIS, stale: float = STALE):
        self.rng, self.hyst, self.stale = rng, hysteresis, stale
        self.pos: dict[str, Pos] = {}
        self.near: set[frozenset] = set()
        self.by_voice: set[frozenset] = set()    # radio pairs close enough that the real voice is the one they hear

    def update(self, players: list[dict], now: float) -> None:
        for p in players:
            try:
                name = str(p["name"])
                self.pos[name] = Pos(str(p["world"]), float(p["x"]), float(p["y"]), float(p["z"]),
                                     str(p.get("mode", "SURVIVAL")).upper(), now, *radio_of(p))
            except (KeyError, TypeError, ValueError):
                continue

    def forget(self, names) -> None:
        """These players are in no world right now (their server left them out of its post)."""
        for n in names:
            self.pos.pop(n, None)

    def fresh(self, name: str, now: float) -> Pos | None:
        p = self.pos.get(name)
        return p if p is not None and now - p.at <= self.stale else None

    def _close(self, a: str, b: str, now: float) -> bool:
        pa, pb = self.fresh(a, now), self.fresh(b, now)
        if pa is None or pb is None or pa.world != pb.world:
            self.near.discard(frozenset((a, b)))
            return False
        d = math.dist((pa.x, pa.y, pa.z), (pb.x, pb.y, pb.z))
        key = frozenset((a, b))
        limit = self.rng + (self.hyst if key in self.near else 0.0)
        if d <= limit:
            self.near.add(key)
            return True
        self.near.discard(key)
        return False

    def listeners(self, speaker: str, candidates, now: float) -> list[str]:
        """Who should get the speaker's audio right now, nearest first, capped."""
        ps = self.fresh(speaker, now)
        if ps is None:
            return []
        out = []
        for c in candidates:
            if c == speaker or not self._close(speaker, c, now):
                continue
            pc = self.pos[c]
            if ps.mode == "SPECTATOR" and pc.mode != "SPECTATOR":
                continue
            out.append((math.dist((ps.x, ps.y, ps.z), (pc.x, pc.y, pc.z)), c))
        out.sort()
        return [c for _, c in out[:MAX_LISTENERS]]

    def _voice_is_enough(self, a: str, b: str, pa: Pos, pb: Pos) -> bool:
        """Both on one channel: does b hear a's real voice well enough to leave the radio out? Within RADIO_NEAR, and
        then until RADIO_NEAR + RADIO_NEAR_HYSTERESIS."""
        key = frozenset((a, b))
        if pa.world != pb.world:
            self.by_voice.discard(key)
            return False
        d = math.dist((pa.x, pa.y, pa.z), (pb.x, pb.y, pb.z))
        if d <= RADIO_NEAR + (RADIO_NEAR_HYSTERESIS if key in self.by_voice else 0.0):
            self.by_voice.add(key)
            return True
        self.by_voice.discard(key)
        return False

    def radio_listeners(self, speaker: str, candidates, now: float, skip=()) -> tuple[int, list[str]]:
        """(channel, who hears the speaker's radio): everyone on the speaker's channel on the same server, any world or
        distance, except the speaker and those in `skip` (they get the real voice) who are close enough to hear it
        well (RADIO_NEAR); the others in `skip` get the radio instead of a voice too faint to hear. Spectators never
        talk or listen."""
        ps = self.fresh(speaker, now)
        if ps is None or not ps.tx or ps.mode == "SPECTATOR":
            return 0, []
        srv, out = server_of(ps.world), []
        for c in candidates:
            if c == speaker:
                continue
            pc = self.fresh(c, now)
            if pc is None or ps.tx not in pc.rx or pc.mode == "SPECTATOR" or server_of(pc.world) != srv:
                continue
            if c in skip and self._voice_is_enough(speaker, c, ps, pc):
                continue
            out.append(c)
            if len(out) >= MAX_RADIO_LISTENERS:
                break
        return ps.tx, out


@dataclass
class Peer:
    """One voice socket. Everything sent to it goes through its own outbox + writer task, so a listener that stops
    reading only ever delays (and then drops) its own audio, never anyone else's."""
    name: str
    ws: web.WebSocketResponse
    state: str = "off"
    window: list = field(default_factory=list)   # timestamps of recent frames (rate limit)
    state_window: list = field(default_factory=list)
    audio: collections.deque = field(default_factory=lambda: collections.deque(maxlen=OUTBOX_AUDIO))
    control: collections.deque = field(default_factory=lambda: collections.deque(maxlen=OUTBOX_CONTROL))
    wake: asyncio.Event = field(default_factory=asyncio.Event)
    writer: asyncio.Task | None = None
    dropped: int = 0
    radio: tuple = (0, ())                       # last {"t": "radio"} sent to this client (only changes are sent)
    last_audio: float = -1e9                     # clock() of the last frame relayed from this speaker (name tag mic)
    known: dict = field(default_factory=dict)    # speaker -> the state this client was last told (state_sync)

    def push_audio(self, frame: bytes) -> None:
        if len(self.audio) == self.audio.maxlen:
            self.dropped += 1                  # deque(maxlen) drops the oldest: latency stays bounded
        self.audio.append(frame)
        self.wake.set()

    def push_control(self, msg: str) -> None:
        self.control.append(msg)
        self.wake.set()

    async def run_writer(self) -> None:
        try:
            while not self.ws.closed:
                await self.wake.wait()
                self.wake.clear()
                while (self.control or self.audio) and not self.ws.closed:
                    if self.control:            # state changes first: icons must not lag behind audio
                        await self.ws.send_str(self.control.popleft())
                    else:
                        await self.ws.send_bytes(self.audio.popleft())
        except (ConnectionError, RuntimeError):
            pass

    def start(self) -> None:
        if self.writer is None:
            self.writer = asyncio.get_running_loop().create_task(self.run_writer())

    def stop(self) -> None:
        if self.writer is not None:
            self.writer.cancel()

    def allow_state(self, now: float) -> bool:
        self.state_window = [t for t in self.state_window if now - t < 1.0]
        if len(self.state_window) >= MAX_STATES_PER_SEC:
            return False
        self.state_window.append(now)
        return True

    def allow(self, now: float) -> bool:
        self.window = [t for t in self.window if now - t < 1.0]
        if len(self.window) >= MAX_FRAMES_PER_SEC:
            return False
        self.window.append(now)
        return True


class Relay:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.index = RangeIndex()
        self.peers: dict[str, Peer] = {}
        self.signal = 1.0
        self.signal_at = 0.0                         # when the smp last reported it (a stale low signal resets)
        self.on_smp: set[str] = set()                # players whose game connection is to the smp (the finale's server)
        self.previews: dict[str, float] = {}         # ops previewing the finale: their own signal (review EVENTS-14)

    async def add(self, peer: Peer) -> None:
        old = self.peers.get(peer.name)
        self.peers[peer.name] = peer
        peer.start()
        v = self._signal_for(peer.name)
        if v < 1.0:                                  # joining mid-finale (or mid-preview): hear the static at once
            peer.push_control(json.dumps({"t": "signal", "v": round(v, 3)}))
        if old is not None and not old.ws.closed:
            await old.ws.close(code=4000, message=b"voice opened elsewhere")

    def remove(self, peer: Peer) -> None:
        peer.stop()
        if self.peers.get(peer.name) is peer:
            del self.peers[peer.name]

    def audio_out(self, speaker: str, data: bytes) -> tuple[list[str], bytes] | None:
        """Validate a client audio frame; return (listeners, frame to send) or None to drop it. Radio: radio_out."""
        out = self.route(speaker, data)
        return None if out is None else out[:2]

    def route(self, speaker: str, data: bytes):
        """(near listeners, voice frame, radio listeners, radio frame) or None to drop the frame."""
        if len(data) < 4 or data[0] != 0x01 or data[1] not in CODECS or len(data) - 4 > MAX_PAYLOAD:
            return None
        peer = self.peers.get(speaker)
        now = self.clock()
        # only a speaker who shows as talking is heard: no talking without the icon (the client sends "talking"
        # before its first frame on the same socket, so nothing real is lost)
        if peer is None or peer.state != "talking" or not peer.allow(now):
            return None
        peer.last_audio = now
        near = self.index.listeners(speaker, self.peers.keys(), now)
        name = speaker.encode("utf-8")[:255]
        ch, radio = self.index.radio_listeners(speaker, self.peers.keys(), now, skip=set(near))
        on_radio = set(radio)                       # never both: whoever gets the radio gets no voice frame (no echo)
        targets = [n for n in near if n not in on_radio and self.peers[n].state not in NO_LISTEN]
        radio = [n for n in radio if self.peers[n].state not in NO_LISTEN]
        rframe = b"\x02" + bytes([ch, len(name)]) + name + data[1:] if radio else b""
        return targets, b"\x01" + bytes([len(name)]) + name + data[1:], radio, rframe

    async def send_audio(self, speaker: str, data: bytes) -> int:
        out = self.route(speaker, data)
        if out is None:
            return 0
        targets, frame, radio, rframe = out
        for group, f in ((targets, frame), (radio, rframe)):
            for n in group:
                p = self.peers.get(n)
                if p is not None and not p.ws.closed:
                    p.push_audio(f)             # never awaits a listener's socket
        return len(targets) + len(radio)

    def radio_sync(self, names) -> None:
        """Tell each of these players' voice clients what the server says about their radio, when it changed (the HUD
        shows the channel; the client never decides who hears what)."""
        now = self.clock()
        for n in names:
            p = self.peers.get(n)
            if p is None or p.ws.closed:
                continue
            pos = self.index.fresh(n, now)
            cur = (pos.tx, tuple(sorted(pos.rx))) if pos is not None and pos.mode != "SPECTATOR" else (0, ())
            if cur != p.radio:
                p.radio = cur
                p.push_control(json.dumps({"t": "radio", "tx": cur[0], "rx": list(cur[1])}))

    async def set_state(self, speaker: str, state: str) -> None:
        peer = self.peers.get(speaker)
        if peer is None or state not in STATES or state == peer.state or not peer.allow_state(self.clock()):
            return
        peer.state = state
        msg = json.dumps({"t": "state", "name": speaker, "s": state})
        now = self.clock()
        # everyone who hears them + spectators who see them, each once
        for n in dict.fromkeys(self.index.listeners(speaker, self.peers.keys(), now) + self._hearers_of(speaker, now)):
            p = self.peers.get(n)
            if p is not None and not p.ws.closed:
                p.known[speaker] = state
                p.push_control(msg)

    async def set_state_gone(self, peer: Peer) -> None:
        """A closed voice socket shows as "off" to everyone who was near."""
        msg = json.dumps({"t": "state", "name": peer.name, "s": "off"})
        for n in self.index.listeners(peer.name, self.peers.keys(), self.clock()):
            p = self.peers.get(n)
            if p is not None and not p.ws.closed:
                p.push_control(msg)
        for p in self.peers.values():
            p.known.pop(peer.name, None)

    def state_sync(self, names) -> None:
        """The mic beside name tags (client SmpVoiceTags) needs everyone's state, but set_state only reaches who is near
        at the moment it changes: someone walking up to a player who muted earlier learns it here, with each positions
        post. Only news is sent (Peer.known); a pair that drifts apart is forgotten (a shown mark is cleared with "off"),
        so meeting again sends it anew."""
        now = self.clock()
        for s in names:
            sp = self.peers.get(s)
            if sp is None or sp.ws.closed:
                continue
            near = dict.fromkeys(self.index.listeners(s, self.peers.keys(), now) + self._hearers_of(s, now))
            for n, p in self.peers.items():
                if n not in near or p.ws.closed:
                    if p.known.pop(s, "off") not in ("off", "idle") and not p.ws.closed:   # no stale mic out of range
                        p.push_control(json.dumps({"t": "state", "name": s, "s": "off"}))
                elif p.known.get(s, "off") != sp.state:
                    p.known[s] = sp.state
                    p.push_control(json.dumps({"t": "state", "name": s, "s": sp.state}))

    def set_signal(self, v) -> bool:
        """The finale's signal strength from smp-polish (positions post). Pushed to every voice client when it moved by
        at least 0.02 (or reached 0 / 1 exactly), so 5 posts a second don't become 5 messages a second."""
        try:
            v = max(0.0, min(1.0, float(v)))
        except (TypeError, ValueError):
            return False
        self.signal_at = self.clock()
        if v != v or (abs(v - self.signal) < 0.02 and v not in (0.0, 1.0)) or v == self.signal:
            return False
        self.signal = v
        self._push_signal(self.on_smp, v)
        return True

    def _signal_for(self, name: str) -> float:
        if name in self.previews:
            return self.previews[name]
        return self.signal if name in self.on_smp else 1.0

    def set_previews(self, d) -> None:
        """Previewing ops' own signal ({name: 0..1}, smp positions post; absent = nobody). Only that op's voice client
        gets it; when their preview ends they go back to what everyone on their server has."""
        new: dict[str, float] = {}
        if isinstance(d, dict):
            for n, v in list(d.items())[:20]:
                try:
                    v = max(0.0, min(1.0, float(v)))
                except (TypeError, ValueError):
                    continue
                if isinstance(n, str) and n in self.on_smp and v == v:
                    new[n] = v
        old, self.previews = self.previews, {}
        for n in old.keys() - new.keys():
            self._send_signal(n, self._signal_for(n))
        for n, v in new.items():
            was = old.get(n)
            if was is not None and v == was or was is not None and abs(v - was) < 0.02 and v not in (0.0, 1.0):
                new[n] = was                         # small moves aren't sent (as for the shared signal)
            else:
                self._send_signal(n, v)
        self.previews = new

    def _send_signal(self, name: str, v: float) -> None:
        p = self.peers.get(name)
        if p is not None and not p.ws.closed:
            p.push_control(json.dumps({"t": "signal", "v": round(v, 3)}))

    def _push_signal(self, names, v: float) -> None:
        msg = json.dumps({"t": "signal", "v": round(v, 3)})
        for n in names:
            if n in self.previews:                   # a previewing op hears their own preview
                continue
            p = self.peers.get(n)
            if p is not None and not p.ws.closed:
                p.push_control(msg)

    def smp_players(self, names) -> None:
        """Who is on the smp now (its positions post). The finale is the season's: arena and Season 0 players hear
        none of it (review GW-9); someone who hops away gets a clear signal, someone who arrives gets the current one."""
        names = set(names)
        if self.signal < 1.0:
            self._push_signal(self.on_smp - names, 1.0)
            self._push_signal(names - self.on_smp, self.signal)
        self.on_smp = names

    def expire_signal(self, max_age: float = 30.0) -> bool:
        """A low signal the smp stopped reporting (crash, stop, archive) goes back to clear (review EVENTS-9)."""
        if self.clock() - self.signal_at > max_age and self.previews:
            self.set_previews({})
        if self.signal >= 1.0 or self.clock() - self.signal_at <= max_age:
            return False
        self.signal = 1.0
        self._push_signal(self.on_smp, 1.0)
        return True

    def tags(self, names) -> dict[str, str]:
        """Name tag voice marks for smp-polish ({name: "talking" | "muted"}; nothing = no mark). Talking = says so AND
        audio flowed in the last TAG_TALK_HOLD s (a held push-to-talk with a silent mic shows nothing). Muted covers
        deafened. Asked with every positions post, so the mark follows the voice within a post or two (~0.2-0.4 s)."""
        now, out = self.clock(), {}
        for n in names:
            p = self.peers.get(n)
            if p is None or p.ws.closed:
                continue
            if p.state == "talking" and now - p.last_audio <= TAG_TALK_HOLD:
                out[n] = "talking"
            elif p.state in ("muted", "deafened"):
                out[n] = "muted"
        return out

    def _hearers_of(self, speaker: str, now: float) -> list[str]:
        """Spectators near a non-spectator see their state too (they hear them)."""
        return [n for n in self.peers if n != speaker and speaker in self.index.listeners(n, [speaker], now)]


# ---------------------------------------------------------------- aiohttp handlers

async def handle_voice(request: web.Request) -> web.StreamResponse:
    from .app import current_player  # avoid an import cycle
    app = request.app
    cfg = app["cfg"]
    if request.headers.get("Origin") != cfg.origin:
        return web.Response(status=403, text="bad origin")
    player = current_player(request)
    if player is None:
        return web.Response(status=401, text="not logged in")
    if player.banned:
        return web.Response(status=403, text="banned")
    from .discord import DiscordError
    try:                                         # same rule as /connect: only current members of the Discord server
        if not await app["discord"].is_member(player.discord_id):
            return web.Response(status=403, text="not in the Discord server")
    except DiscordError:
        return web.Response(status=503, text="Discord unavailable, try again")
    ws = web.WebSocketResponse(heartbeat=30, max_msg_size=4096)
    await ws.prepare(request)
    relay: Relay = app["voice"]
    peer = Peer(player.mc_name, ws)
    await relay.add(peer)
    from .bridge import Conn
    vconn = Conn(ws)
    voice_conns = app["voice_conns"].setdefault(player.discord_id, set())
    voice_conns.add(vconn)
    await ws.send_str(json.dumps({"t": "hello", "you": player.mc_name, "range": RANGE}))
    try:
        async for msg in ws:
            if msg.type == WSMsgType.BINARY:
                await relay.send_audio(peer.name, msg.data)
            elif msg.type == WSMsgType.TEXT:
                try:
                    d = json.loads(msg.data)
                except (ValueError, RecursionError):     # (Python 3.12: 4000 nested "[" is a RecursionError)
                    continue
                if isinstance(d, dict) and d.get("t") == "state":
                    await relay.set_state(peer.name, str(d.get("s", "")))
    finally:
        voice_conns.discard(vconn)
        if not voice_conns and app["voice_conns"].get(player.discord_id) is voice_conns:
            del app["voice_conns"][player.discord_id]
        relay.remove(peer)
        await relay.set_state_gone(peer)
    return ws


async def handle_positions(request: web.Request) -> web.Response:
    """smp-polish → gateway, over the docker network only (nginx always adds X-Real-IP: those requests are refused)."""
    from .config import internal_source
    cfg = request.app["cfg"]
    if request.headers.get("X-Real-IP") is not None:
        return web.Response(status=404)
    source = internal_source(cfg, request.headers.get("X-SMP-Secret", ""))
    if source is None:
        return web.Response(status=403)
    try:
        d = await request.json()
        players = d["players"]
        if not isinstance(players, list) or len(players) > 200:
            return web.Response(status=400)
    except (ValueError, KeyError, TypeError):
        return web.Response(status=400)
    if source in ("race", "fps", "kitpvp") and source in request.app:
        request.app[source].hear()                  # its main thread runs: its page may let people in (plots.Door; the plots and Brawl sleep instead)
    # a server only speaks for players whose game connection goes to it; worlds are per server ("world" exists on all)
    here = {c.name for cs in request.app["conns"].values() for c in cs if getattr(c, "server", "smp") == source}
    mine = []
    for p in players:
        if isinstance(p, dict) and p.get("name") in here:
            mine.append({**p, "world": f"{source}:{p.get('world')}"})
    relay = request.app["voice"]
    relay.index.update(mine, relay.clock())
    # this server speaks for `here`: someone it leaves out (dead, waiting to deploy, still joining after a hop) is off
    # the air with this post, not when their last row turns STALE seconds later
    relay.index.forget(here - {p.get("name") for p in mine})
    relay.radio_sync(here)
    relay.state_sync(here)                          # voice states for the mic beside name tags
    if source == "smp":
        relay.smp_players(here)
        if "signal" in d:                            # season finale (only the season server speaks for it)
            relay.set_signal(d.get("signal"))
            relay.set_previews(d.get("previews"))   # an op's private preview of it
    relay.expire_signal()                            # any server's post notices a smp that went quiet
    inputs = request.app.get("inputs")              # input badges (inputs.py): piggyback on this frequent post
    return web.json_response({"inputs": inputs.for_names(here) if inputs is not None else {},
                              "handlight": inputs.handlights(here) if inputs is not None else [],
                              "voice": request.app["voice"].tags(here)})     # mic in the name tag (smp-polish VoiceTags)
