"""A tiny Minecraft Java client for the test stack: no browser, no rendering, a raw TCP connection to Velocity.

Just enough of the protocol to join, stay online (keep-alives, teleports, chunk batches), speak plugin channels and
count what a vanilla client is told about entities. Packet ids come from Mojang's own report (data generator,
`--reports` → packets.json) for the pinned game version, see IDS.
"""
from __future__ import annotations

import hashlib
import socket
import struct
import threading
import time
import zlib

PROTOCOL = 777          # 26.3
# play ids, 26.3 (server jar --reports → generated/reports/packets.json)
CB = {"add_entity": 1, "chunk_batch_finished": 11, "custom_payload": 24, "disconnect": 32, "entity_position_sync": 35,
      "keep_alive": 45, "move_entity_pos": 54, "move_entity_pos_rot": 55, "ping": 62, "player_position": 73,
      "remove_entities": 78, "set_entity_data": 101, "set_passengers": 109, "start_configuration": 120, "teleport_entity": 128,
      "command_suggestions": 15, "commands": 16, "system_chat": 124}
SB = {"accept_teleportation": 0, "attack": 1, "chat": 9, "chat_command": 7, "client_tick_end": 13, "command_suggestion": 15, "interact": 26, "move_player_pos_rot": 31,
      "player_action": 41, "player_input": 43, "set_carried_item": 54, "use_item": 67, "use_item_on": 66, "chunk_batch_received": 11, "configuration_acknowledged": 16, "custom_payload": 22,
      "keep_alive": 28, "player_loaded": 44, "pong": 45}
ENTITY_TYPES = {70: "interaction", 73: "item_display", 159: "player"}
CB_NAMES = {v: k for k, v in CB.items()}


def varint(n: int) -> bytes:
    n &= 0xFFFFFFFF
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def string(s: str) -> bytes:
    b = s.encode()
    return varint(len(b)) + b


class Reader:
    def __init__(self, data: bytes):
        self.d, self.p = data, 0

    def varint(self) -> int:
        n = shift = 0
        while True:
            b = self.d[self.p]
            self.p += 1
            n |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                return n - (1 << 32) if n & (1 << 31) else n

    def take(self, n: int) -> bytes:
        self.p += n
        return self.d[self.p - n:self.p]

    def string(self) -> str:
        return self.take(self.varint()).decode()

    def unpack(self, fmt: str):
        return struct.unpack(fmt, self.take(struct.calcsize(fmt)))

    def rest(self) -> bytes:
        return self.d[self.p:]


def offline_uuid(name: str) -> bytes:
    h = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode()).digest())
    h[6] = h[6] & 0x0F | 0x30
    h[8] = h[8] & 0x3F | 0x80
    return bytes(h)


class McClient:
    """One player. `channels` = plugin channels it registers (a vanilla client registers none)."""

    def __init__(self, port: int, name: str, channels: tuple[str, ...] = (), host: str = "127.0.0.1"):
        """`host`: the address in the handshake (Velocity's forced hosts pick the server by it)."""
        self.name, self.channels = name, channels
        self.rot, self.seq = (0.0, 0.0), 0
        self.tree, self.offered = b"", None
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=30)
        self.threshold = -1
        self.trace = [] if __import__("os").environ.get("MCCLIENT_TRACE") else None
        self.state = "login"
        self.lock = threading.Lock()
        self.events: list[tuple] = []        # (time, kind, ...) of everything entity-related, in order
        self.payloads: list[tuple[float, str, bytes]] = []
        self.on_payload = None               # callback(channel, data)
        self.pos = None
        self.entity_id = None
        self.kicked = None
        self.closed = False
        self.loaded = threading.Event()
        # Velocity listens with haproxy-protocol on (the gateway is its only client in production): a PROXY v2 header first
        self.sock.sendall(b"\r\n\r\n\x00\r\nQUIT\n" + b"\x21\x11" + struct.pack(">H", 12) + socket.inet_aton("127.0.0.1") * 2
                          + struct.pack(">HH", self.sock.getsockname()[1], port))
        self._raw(varint(0) + varint(PROTOCOL) + string(host) + struct.pack(">H", port) + varint(2))
        self._raw(varint(0) + string(name) + offline_uuid(name))
        threading.Thread(target=self._loop, daemon=True).start()

    # ------------------------------------------------------------ framing
    def _raw(self, body: bytes):
        with self.lock:
            if self.threshold >= 0:
                body = varint(0) + body if len(body) < self.threshold else varint(len(body)) + zlib.compress(body)
            self.sock.sendall(varint(len(body)) + body)

    def send(self, pid: int, data: bytes = b""):
        if self.trace is not None:
            self.trace.append((self.state, "out", pid, data[:24].hex()))
        try:
            self._raw(varint(pid) + data)
        except OSError:
            self.closed = True

    def _read(self, n: int) -> bytes:
        buf = bytearray()
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise EOFError
            buf += chunk
        return bytes(buf)

    def _frame(self) -> bytes:
        n = shift = 0
        while True:
            b = self._read(1)[0]
            n |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                break
        body = self._read(n)
        if self.threshold >= 0:
            r = Reader(body)
            size = r.varint()
            body = zlib.decompress(r.rest()) if size else r.rest()
        return body

    # ------------------------------------------------------------ the session
    def _loop(self):
        try:
            self.sock.settimeout(60)
            while True:
                r = Reader(self._frame())
                pid = r.varint()
                if self.trace is not None and len(self.trace) < 400:
                    self.trace.append((self.state, "in", pid, len(r.d)))
                getattr(self, "_" + self.state)(pid, r)
        except (EOFError, OSError, struct.error, IndexError, zlib.error) as e:
            self.closed = True
            self.events.append((time.time(), "closed", repr(e)))

    def _login(self, pid, r):
        if pid == 0:
            self.kicked = r.rest().decode(errors="replace")
        elif pid == 3:
            self.threshold = r.varint()
        elif pid == 2:                                   # login_finished → login_acknowledged; configuration starts
            self.send(3)
            self.state = "configuration"
            # (no client_information here: Velocity holds what it gets this early and hands it to the backend once that
            # is in play, where packet 0 means something else; the server's defaults are fine for a test client)

    def _configuration(self, pid, r):
        if pid == 4:
            self.send(4, r.rest())
        elif pid == 5:
            self.send(5, r.rest())
        elif pid == 15:                                  # select_known_packs: we know none, send every registry
            self.send(7, varint(0))
        elif pid == 3:                                   # finish_configuration
            self.send(3)
            self.state = "play"
        elif pid == 2:
            self.kicked = r.rest().decode(errors="replace")

    def _play(self, pid, r):
        now = time.time()
        if pid == CB["keep_alive"]:
            self.send(SB["keep_alive"], r.rest())
        elif pid == CB["ping"]:
            self.send(SB["pong"], r.rest())
        elif pid == CB["chunk_batch_finished"]:
            self.send(SB["chunk_batch_received"], struct.pack(">f", 20.0))
        elif pid == CB["player_position"]:
            tid = r.varint()
            self.pos = r.unpack(">ddd")
            r.unpack(">ddd")                             # velocity
            rot = self.rot = r.unpack(">ff")
            # 26.x: the answer repeats where the client now is (id, x, y, z, yaw, pitch)
            self.send(SB["accept_teleportation"], varint(tid) + struct.pack(">dddff", *self.pos, *rot))
            if not self.loaded.is_set():
                self.send(SB["player_loaded"])
                if self.channels:
                    self.send(SB["custom_payload"], string("minecraft:register") + "\0".join(self.channels).encode())
                self.loaded.set()
        elif pid == 50:                                  # login (play): our own entity id
            self.entity_id = r.unpack(">i")[0]
        elif pid == CB["start_configuration"]:
            self.send(SB["configuration_acknowledged"])
            self.state = "configuration"
        elif pid == CB["disconnect"]:
            self.kicked = r.rest().decode(errors="replace")
        elif pid == CB["custom_payload"]:
            channel = r.string()
            data = r.rest()
            self.payloads.append((now, channel, data))
            if self.on_payload:
                self.on_payload(channel, data)
        elif pid == CB["add_entity"]:
            eid = r.varint()
            r.take(16)
            kind = r.varint()
            self.events.append((now, "add", eid, ENTITY_TYPES.get(kind, kind), r.unpack(">ddd")))
        elif pid == CB["remove_entities"]:
            self.events.append((now, "remove", [r.varint() for _ in range(r.varint())]))
        elif pid == CB["set_passengers"]:
            eid = r.varint()
            self.events.append((now, "passengers", eid, [r.varint() for _ in range(r.varint())]))
        elif pid in (CB["entity_position_sync"], CB["teleport_entity"]):
            eid = r.varint()
            self.events.append((now, CB_NAMES[pid], eid, r.unpack(">ddd")))
        elif pid in (CB["move_entity_pos"], CB["move_entity_pos_rot"]):
            eid = r.varint()
            self.events.append((now, CB_NAMES[pid], eid, tuple(v / 4096 for v in r.unpack(">hhh"))))   # a relative move
        elif pid == CB["commands"]:
            self.tree = r.rest()                         # the command tree as it came (has_word)
        elif pid == CB["command_suggestions"]:
            r.varint(), r.varint(), r.varint()
            self.offered = [(r.string(), r.take(1) == b"\1" and self._skip(r))[0] for _ in range(r.varint())]
        elif pid == CB["system_chat"]:
            self.events.append((now, "chat", r.rest()))
        elif pid == CB["set_entity_data"]:
            self.events.append((now, CB_NAMES[pid], r.varint(), r.rest()))

    # ------------------------------------------------------------ for tests
    def plugin(self, channel: str, data: bytes):
        self.send(SB["custom_payload"], string(channel) + data)

    def since(self, t: float, kind: str | None = None) -> list[tuple]:
        return [e for e in list(self.events) if e[0] >= t and (kind is None or e[1] == kind)]

    def glows(self, eid: int, since: float = 0) -> list[tuple[float, bool]]:
        """Every time the server told this client the entity's shared flags (sneaking, on fire...): when, and was it glowing."""
        out = []
        for e in list(self.events):
            # (the flags are the first value, index 0 of type 0, one byte; where they aren't sent the packet starts with another index)
            if e[1] == "set_entity_data" and e[2] == eid and e[0] >= since and e[3][:2] == b"\0\0":
                out.append((e[0], bool(e[3][2] & 0x40)))
        return out

    def where(self, eid: int):
        """Where a vanilla client has the entity now: its spawn position, absolute moves and relative moves, in order."""
        pos = None
        for e in list(self.events):
            if e[1] == "add" and e[2] == eid:
                pos = list(e[4])
            elif e[1] in ("entity_position_sync", "teleport_entity") and e[2] == eid:
                pos = list(e[3])
            elif e[1] in ("move_entity_pos", "move_entity_pos_rot") and e[2] == eid and pos:
                pos = [p + d for p, d in zip(pos, e[3])]
        return pos

    @staticmethod
    def _skip(r):
        raise NotImplementedError("a suggestion with a tooltip")

    def has_word(self, word: str) -> bool:
        """Is `word` a command (or an argument's name) in the tree the server sent?"""
        return string(word) in self.tree

    def suggest(self, line: str, timeout: float = 5) -> list[str]:
        """What Tab offers for "/plot vis" or "//set sto"."""
        self.offered = None
        self.send(SB["command_suggestion"], varint(1) + string(line))
        end = time.time() + timeout
        while self.offered is None and time.time() < end:
            time.sleep(0.02)
        return self.offered or []

    # ------------------------------------------------------------ a player's hands (creative): what a real client sends
    def command(self, line: str):
        """"/plot home" or "//set stone": exactly what typing it sends."""
        self.send(SB["chat_command"], string(line[1:]))

    def look(self, yaw: float, pitch: float):
        self.move(*self.pos, yaw, pitch)

    def move(self, x, y, z, yaw=None, pitch=None, ground=False):
        self.pos = (x, y, z)
        self.rot = (self.rot[0] if yaw is None else yaw, self.rot[1] if pitch is None else pitch)
        self.send(SB["move_player_pos_rot"], struct.pack(">dddffB", *self.pos, *self.rot, int(ground)))
        self.send(SB["client_tick_end"])                 # (two positions in one client tick: "Invalid move player packet")

    def hold(self, slot: int):
        self.send(SB["set_carried_item"], struct.pack(">h", slot))

    @staticmethod
    def _at(x, y, z) -> bytes:
        return struct.pack(">Q", (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF)

    def _next(self) -> bytes:
        self.seq += 1
        return varint(self.seq)

    def dig(self, x, y, z, face=1):
        """Left click on a block: in creative it breaks at once."""
        self.send(SB["player_action"], varint(0) + self._at(x, y, z) + bytes([face]) + self._next())

    def use_on(self, x, y, z, face=1):
        """Right click on a block's face (0 down, 1 up, 2 north, 3 south, 4 west, 5 east)."""
        self.send(SB["use_item_on"], varint(0) + self._at(x, y, z) + varint(face) + struct.pack(">fff??", .5, .5, .5, False, False)
                  + self._next())

    def use(self):
        """Right click in the air."""
        self.send(SB["use_item"], varint(0) + self._next() + struct.pack(">ff", *self.rot))

    def sneak(self, on: bool):
        """The sneak key goes down or up."""
        self.send(SB["player_input"], bytes([0x20 if on else 0]))

    def attack(self, eid: int):
        self.send(SB["attack"], varint(eid))

    def interact(self, eid: int):
        self.send(SB["interact"], varint(eid) + varint(0) + b"\0" + b"\0")     # (LP vec3: one zero byte = 0,0,0)

    def close(self):
        self.closed = True
        try:
            self.sock.close()
        except OSError:
            pass
