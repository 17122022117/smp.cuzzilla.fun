"""A small, strict NBT reader/writer (big-endian Java edition NBT, gzip), for schematics (schematics.py).

Reading untrusted uploads: the gzip stream is inflated with a hard size cap (no zip bombs), nesting depth, list and
string lengths are bounded, and any malformed byte raises NbtError. Values come back as plain Python: compound -> dict,
list -> list, byte/short/int/long -> int, float/double -> float, string -> str, byte/int/long arrays -> list[int].
Writing takes explicit types: (tag_type, value) pairs, compounds as {name: (type, value)}.
"""
from __future__ import annotations

import gzip
import io
import struct
import zlib

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY, LONG_ARRAY = range(13)
MAX_DEPTH = 32
MAX_LIST = 4_000_000          # longs in a 256x256x64 region at 16 bits are ~4M
MAX_STRING = 32767


class NbtError(ValueError):
    pass


def inflate(data: bytes, max_bytes: int) -> bytes:
    """gzip (or raw zlib) -> bytes, refusing anything that would inflate past max_bytes."""
    d = zlib.decompressobj(16 + zlib.MAX_WBITS if data[:2] == b"\x1f\x8b" else zlib.MAX_WBITS)
    try:
        out = d.decompress(data, max_bytes + 1)
    except zlib.error as e:
        raise NbtError(f"not a gzip NBT file ({e})") from None
    if len(out) > max_bytes or d.unconsumed_tail:
        raise NbtError(f"too large once unpacked (max {max_bytes // (1024 * 1024)} MB)")
    return out


class _Reader:
    def __init__(self, data: bytes):
        self.b = data
        self.i = 0

    def take(self, n: int) -> bytes:
        if n < 0 or self.i + n > len(self.b):
            raise NbtError("truncated NBT")
        v = self.b[self.i:self.i + n]
        self.i += n
        return v

    def u(self, fmt: str):
        return struct.unpack(">" + fmt, self.take(struct.calcsize(fmt)))[0]

    def string(self) -> str:
        n = self.u("H")
        if n > MAX_STRING:
            raise NbtError("string too long")
        try:
            return self.take(n).decode("utf-8")
        except UnicodeDecodeError:
            raise NbtError("bad string") from None

    def count(self) -> int:
        n = self.u("i")
        if n < 0 or n > MAX_LIST:
            raise NbtError("list too long")
        return n

    def payload(self, t: int, depth: int):
        if depth > MAX_DEPTH:
            raise NbtError("nested too deep")
        if t == BYTE:
            return self.u("b")
        if t == SHORT:
            return self.u("h")
        if t == INT:
            return self.u("i")
        if t == LONG:
            return self.u("q")
        if t == FLOAT:
            return self.u("f")
        if t == DOUBLE:
            return self.u("d")
        if t == BYTE_ARRAY:
            return list(self.take(self.count()))
        if t == STRING:
            return self.string()
        if t == LIST:
            et, n = self.u("b"), self.count()
            if n and not (0 < et <= LONG_ARRAY):
                raise NbtError("bad list type")
            return [self.payload(et, depth + 1) for _ in range(n)]
        if t == COMPOUND:
            out = {}
            while True:
                ct = self.u("b")
                if ct == END:
                    return out
                if not (0 < ct <= LONG_ARRAY):
                    raise NbtError("bad tag type")
                name = self.string()
                out[name] = self.payload(ct, depth + 1)
        if t == INT_ARRAY:
            n = self.count()
            return list(struct.unpack(f">{n}i", self.take(4 * n)))
        if t == LONG_ARRAY:
            n = self.count()
            return list(struct.unpack(f">{n}q", self.take(8 * n)))
        raise NbtError("bad tag type")


def read(data: bytes) -> tuple[str, dict]:
    """Uncompressed NBT bytes -> (root name, root compound)."""
    r = _Reader(data)
    if r.u("b") != COMPOUND:
        raise NbtError("the root is not a compound")
    name = r.string()
    return name, r.payload(COMPOUND, 0)


def _write(out: io.BytesIO, t: int, v) -> None:
    if t == BYTE:
        out.write(struct.pack(">b", v))
    elif t == SHORT:
        out.write(struct.pack(">h", v))
    elif t == INT:
        out.write(struct.pack(">i", v))
    elif t == LONG:
        out.write(struct.pack(">q", v))
    elif t == FLOAT:
        out.write(struct.pack(">f", v))
    elif t == DOUBLE:
        out.write(struct.pack(">d", v))
    elif t == STRING:
        b = v.encode("utf-8")
        out.write(struct.pack(">H", len(b)) + b)
    elif t == LIST:
        et, items = v
        out.write(struct.pack(">bi", et if items else END, len(items)))
        for item in items:
            _write(out, et, item)
    elif t == COMPOUND:
        for name, (ct, cv) in v.items():
            out.write(struct.pack(">b", ct))
            _write(out, STRING, name)
            _write(out, ct, cv)
        out.write(b"\x00")
    elif t == INT_ARRAY:
        out.write(struct.pack(f">i{len(v)}i", len(v), *v))
    elif t == LONG_ARRAY:
        out.write(struct.pack(f">i{len(v)}q", len(v), *v))
    elif t == BYTE_ARRAY:
        out.write(struct.pack(">i", len(v)) + bytes(v))
    else:
        raise NbtError("bad tag type")


def write_gzip(root: dict, name: str = "") -> bytes:
    """{name: (type, value)} root compound -> gzip NBT bytes (mtime 0: the same input gives the same file)."""
    out = io.BytesIO()
    out.write(b"\x0a")
    _write(out, STRING, name)
    _write(out, COMPOUND, root)
    return gzip.compress(out.getvalue(), mtime=0)
