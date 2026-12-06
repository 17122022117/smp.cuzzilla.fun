"""Minimal Minecraft protocol helpers for the gateway bridge.

Only the first two client->server packets are ever parsed (Handshake and Login Start), both of which
are sent before compression/encryption, so plain VarInt framing is enough. After the login start
packet has been rewritten, everything is piped through untouched.
"""
from __future__ import annotations

import hashlib
import ipaddress
import struct

MAX_PREAMBLE = 4096  # handshake + login start never come close to this


class Incomplete(Exception):
    """More bytes are needed."""


class ProtocolError(Exception):
    """The client sent something we refuse to forward."""


# ---------------------------------------------------------------- primitives

def read_varint(buf: bytes, pos: int = 0) -> tuple[int, int]:
    value = 0
    for i in range(5):
        if pos >= len(buf):
            raise Incomplete
        b = buf[pos]
        pos += 1
        value |= (b & 0x7F) << (7 * i)
        if not b & 0x80:
            if value & 0x80000000:  # Java int is signed
                value -= 1 << 32
            return value, pos
    raise ProtocolError("varint too long")


def write_varint(value: int) -> bytes:
    value &= 0xFFFFFFFF
    out = bytearray()
    while True:
        b = value & 0x7F
        value >>= 7
        if value:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def read_string(buf: bytes, pos: int, max_chars: int) -> tuple[str, int]:
    length, pos = read_varint(buf, pos)
    if length < 0 or length > max_chars * 3:
        raise ProtocolError("string length out of range")
    end = pos + length
    if end > len(buf):
        raise Incomplete
    try:
        s = buf[pos:end].decode("utf-8")
    except UnicodeDecodeError as e:
        raise ProtocolError("bad utf-8") from e
    if len(s) > max_chars:
        raise ProtocolError("string too long")
    return s, end


def write_string(s: str) -> bytes:
    data = s.encode("utf-8")
    return write_varint(len(data)) + data


def frame(body: bytes) -> bytes:
    return write_varint(len(body)) + body


def read_frame(buf: bytes, pos: int = 0) -> tuple[bytes, int]:
    """Return (packet body, position after the frame). Raises Incomplete if not all there yet."""
    length, p = read_varint(buf, pos)
    if length <= 0 or length > MAX_PREAMBLE:
        raise ProtocolError("bad frame length")
    end = p + length
    if end > len(buf):
        raise Incomplete
    return buf[p:end], end


def offline_uuid(name: str) -> bytes:
    """Same as Java's UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(UTF_8))."""
    b = bytearray(hashlib.md5(("OfflinePlayer:" + name).encode("utf-8")).digest())
    b[6] = (b[6] & 0x0F) | 0x30
    b[8] = (b[8] & 0x3F) | 0x80
    return bytes(b)


def uuid_str(raw: bytes) -> str:
    h = raw.hex()
    return f"{h[0:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:32]}"


# ---------------------------------------------------------------- packets

INTENT_STATUS = 1
INTENT_LOGIN = 2
INTENT_TRANSFER = 3


def parse_handshake(body: bytes) -> tuple[int, str, int, int]:
    """-> (protocol, address, port, intent)"""
    pid, p = read_varint(body, 0)
    if pid != 0x00:
        raise ProtocolError("first packet is not a handshake")
    try:
        protocol, p = read_varint(body, p)
        address, p = read_string(body, p, 255)
        if p + 2 > len(body):
            raise ProtocolError("truncated handshake")
        (port,) = struct.unpack_from(">H", body, p)
        p += 2
        intent, p = read_varint(body, p)
    except Incomplete as e:  # the frame is complete, so running out of bytes means garbage
        raise ProtocolError("truncated handshake") from e
    if p != len(body):
        raise ProtocolError("trailing bytes in handshake")
    if intent not in (INTENT_STATUS, INTENT_LOGIN, INTENT_TRANSFER):
        raise ProtocolError("bad handshake intent")
    return protocol, address, port, intent


def build_handshake(protocol: int, address: str, port: int, intent: int) -> bytes:
    return b"\x00" + write_varint(protocol) + write_string(address) + struct.pack(">H", port) + write_varint(intent)


def parse_login_start(body: bytes) -> tuple[str, bytes]:
    """-> (name, uuid bytes). Format since 1.20.2: String(16) name, UUID."""
    pid, p = read_varint(body, 0)
    if pid != 0x00:
        raise ProtocolError("expected login start")
    try:
        name, p = read_string(body, p, 16)
    except Incomplete as e:
        raise ProtocolError("truncated login start") from e
    if len(body) - p != 16:
        raise ProtocolError("unexpected login start layout")
    return name, body[p:p + 16]


def build_login_start(name: str) -> bytes:
    return b"\x00" + write_string(name) + offline_uuid(name)


# ---------------------------------------------------------------- the rewriter

class LoginRewriter:
    """Feed client bytes in; get bytes to forward to Velocity out.

    * Handshake: address/port are replaced by fixed values (webcraft puts the whole wss:// URL there).
    * Status: passed through after the handshake.
    * Login/transfer: Login Start name is forced to `bound_name`, UUID to its offline UUID. Nothing may follow the
      Login Start in the same buffer, and later client bytes are held until `server_spoke()` (Velocity's first login
      reply): a real client sends nothing in between, and a second Login Start must never reach Velocity's initial
      login handler.
    """

    def __init__(self, bound_name: str, forward_host: str, forward_port: int):
        self.bound_name = bound_name
        self.forward_host = forward_host
        self.forward_port = forward_port
        self.buf = b""
        self.stage = "handshake"  # -> "login" -> "hold" (login intent only) -> "done"
        self.held = b""
        self.intent: int | None = None
        self.client_name: str | None = None

    @property
    def done(self) -> bool:
        """The preamble (handshake + Login Start) has been seen and rewritten."""
        return self.stage in ("hold", "done")

    def server_spoke(self) -> bytes:
        """Velocity sent its first bytes: stop holding. Returns the held client bytes to forward now."""
        if self.stage != "hold":
            return b""
        self.stage = "done"
        out, self.held = self.held, b""
        return out

    def feed(self, data: bytes) -> bytes:
        if self.stage == "done":
            return data
        if self.stage == "hold":
            self.held += data
            if len(self.held) > MAX_PREAMBLE:
                raise ProtocolError("client kept sending before the server answered")
            return b""
        self.buf += data
        out = bytearray()
        while not self.done:
            try:
                body, end = read_frame(self.buf)
            except Incomplete:
                # Fail fast: once the length is known, the next byte must be packet id 0x00.
                try:
                    _, p = read_varint(self.buf, 0)
                    if p < len(self.buf) and self.buf[p] != 0x00:
                        raise ProtocolError("unexpected packet id")
                except Incomplete:
                    pass
                if len(self.buf) > MAX_PREAMBLE:
                    raise ProtocolError("preamble too large")
                break
            self.buf = self.buf[end:]
            if self.stage == "handshake":
                protocol, _addr, _port, intent = parse_handshake(body)
                self.intent = intent
                out += frame(build_handshake(protocol, self.forward_host, self.forward_port, intent))
                self.stage = "done" if intent == INTENT_STATUS else "login"
            else:
                self.client_name, _ = parse_login_start(body)
                if self.buf:
                    raise ProtocolError("data after login start")
                out += frame(build_login_start(self.bound_name))
                self.stage = "hold"
        if self.stage == "done" and self.buf:  # status: the rest is ping traffic, passed through
            out += self.buf
            self.buf = b""
        return bytes(out)


def is_handshake_start(data: bytes) -> bool:
    """True if `data` plausibly starts with a framed Minecraft handshake (raw TCP-over-WS mode).

    webcraft's first attempt on a new URL speaks the Eaglercraft protocol instead: a text frame
    "Accept: MOTD" or a binary frame starting 0x01 0x02. Those must be rejected so it falls back to raw mode.
    """
    try:
        body, _ = read_frame(data)
        parse_handshake(body)
        return True
    except Incomplete:
        # A frame split across WS messages: accept if what we have so far is consistent.
        try:
            length, p = read_varint(data, 0)
        except (Incomplete, ProtocolError):
            return False
        return 0 < length <= MAX_PREAMBLE and (p >= len(data) or data[p] == 0x00)
    except ProtocolError:
        return False


# ---------------------------------------------------------------- PROXY protocol v2

PROXY_V2_SIG = b"\r\n\r\n\x00\r\nQUIT\n"


def proxy_v2_header(src_ip: str, src_port: int, dst_ip: str = "127.0.0.1", dst_port: int = 25577) -> bytes:
    src = ipaddress.ip_address(src_ip)
    dst = ipaddress.ip_address(dst_ip)
    if src.version != dst.version:
        if src.version == 4:
            src = ipaddress.IPv6Address("::ffff:" + str(src))
        else:
            dst = ipaddress.IPv6Address("::ffff:" + str(dst))
    if src.version == 4:
        fam, addrs = 0x11, src.packed + dst.packed + struct.pack(">HH", src_port, dst_port)
    else:
        fam, addrs = 0x21, src.packed + dst.packed + struct.pack(">HH", src_port, dst_port)
    return PROXY_V2_SIG + bytes([0x21, fam]) + struct.pack(">H", len(addrs)) + addrs
