"""A small, strict NBT reader/writer (big-endian Java edition NBT, gzip), for schematics (schematics.py).

Reading untrusted uploads: the gzip stream is inflated with a hard size cap (no zip bombs), nesting depth, list and
string lengths are bounded, and any malformed byte raises NbtError. The inflate cap bounds bytes, not objects (an empty
compound is 1 byte inflated but a ~70-byte dict), so the reader also has a tag budget: at most MAX_NODES tags walked
and MAX_KEPT turned into Python objects; past either it stops at once. Subtrees the caller throws away anyway (`skip`:
compound keys such as a schematic's TileEntities) are walked without building anything.
Values come back as plain Python: compound -> dict, list -> list, byte/short/int/long -> int, float/double -> float,
string -> str, byte/int/long arrays -> array.array of typecode "b"/"i"/"q" (compact, and tells a LONG_ARRAY apart from
a list of longs).
Writing takes explicit types: (tag_type, value) pairs, compounds as {name: (type, value)}.
"""
from __future__ import annotations

import array
import gzip
import io
import struct
import sys
import zlib

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY, LONG_ARRAY = range(13)
MAX_DEPTH = 32
MAX_LIST = 4_000_000          # longs in a 256x256x64 region at 16 bits are ~4M
MAX_STRING = 32767
MAX_NODES = 1_000_000         # tags walked (kept or skipped): bounds the CPU time of one read
MAX_KEPT = 200_000            # tags turned into Python objects (arrays count once): bounds the memory
_FIXED = {BYTE: 1, SHORT: 2, INT: 4, LONG: 8, FLOAT: 4, DOUBLE: 8}
_ARRAY = {BYTE_ARRAY: ("b", 1), INT_ARRAY: ("i", 4), LONG_ARRAY: ("q", 8)}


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


def java_utf8(b: bytes) -> str:
    """Java writes NBT strings in "modified UTF-8": NUL as C0 80 and characters beyond the BMP (emoji) as two 3-byte
    surrogates. Real Litematica names with emoji used to be refused (review GW-7). Plain UTF-8 decodes the same way."""
    try:
        return b.decode("utf-8")
    except UnicodeDecodeError:
        s = b.replace(b"\xc0\x80", b"\x00").decode("utf-8", "surrogatepass")
        return s.encode("utf-16", "surrogatepass").decode("utf-16")      # pairs the surrogates (a lone one raises)


class _Reader:
    def __init__(self, data: bytes, skip: frozenset = frozenset()):
        self.b = data
        self.i = 0
        self.skip_keys = skip
        self.walked = 0
        self.kept = 0

    def take(self, n: int) -> bytes:
        if n < 0 or self.i + n > len(self.b):
            raise NbtError("truncated NBT")
        v = self.b[self.i:self.i + n]
        self.i += n
        return v

    def u(self, fmt: str):
        return struct.unpack(">" + fmt, self.take(struct.calcsize(fmt)))[0]

    def spend(self, n: int, keep: bool) -> None:
        self.walked += n
        if keep:
            self.kept += n
        if self.walked > MAX_NODES or self.kept > MAX_KEPT:
            raise NbtError("too many tags")

    def room(self, n: int, keep: bool) -> None:
        if self.walked + n > MAX_NODES or (keep and self.kept + n > MAX_KEPT):
            raise NbtError("too many tags")

    def string(self) -> str:
        n = self.u("H")
        if n > MAX_STRING:
            raise NbtError("string too long")
        try:
            return java_utf8(self.take(n))
        except UnicodeDecodeError:
            raise NbtError("bad string") from None

    def count(self) -> int:
        n = self.u("i")
        if n < 0 or n > MAX_LIST:
            raise NbtError("list too long")
        return n

    def array(self, t: int, keep: bool):
        code, size = _ARRAY[t]
        raw = self.take(size * self.count())
        if not keep:
            return None
        a = array.array(code)
        a.frombytes(raw)
        if sys.byteorder == "little":
            a.byteswap()                         # NBT is big-endian
        return a

    def payload(self, t: int, depth: int, keep: bool = True):
        """One tag's payload. keep=False walks it (same checks, same budget) and builds nothing."""
        if depth > MAX_DEPTH:
            raise NbtError("nested too deep")
        self.spend(1, keep)
        if t in _FIXED:
            raw = self.take(_FIXED[t])
            return struct.unpack(">" + "bhiqfd"[t - 1], raw)[0] if keep else None
        if t in _ARRAY:
            return self.array(t, keep)
        if t == STRING:
            if keep:
                return self.string()
            n = self.u("H")
            if n > MAX_STRING:
                raise NbtError("string too long")
            self.take(n)
            return None
        if t == LIST:
            et, n = self.u("b"), self.count()
            if n and not (0 < et <= LONG_ARRAY):
                raise NbtError("bad list type")
            if not keep and et in _FIXED:        # fixed-size elements: one jump, no loop
                self.spend(1, False)
                self.take(_FIXED[et] * n)
                return None
            self.room(n, keep)                   # every element is at least one tag: refuse a huge list up front
            if not keep:
                for _ in range(n):
                    self.payload(et, depth + 1, False)
                return None
            return [self.payload(et, depth + 1) for _ in range(n)]
        if t == COMPOUND:
            out = {} if keep else None
            while True:
                ct = self.u("b")
                if ct == END:
                    return out
                if not (0 < ct <= LONG_ARRAY):
                    raise NbtError("bad tag type")
                name = self.string()
                if keep and name not in self.skip_keys:
                    out[name] = self.payload(ct, depth + 1)
                else:
                    self.payload(ct, depth + 1, False)
        raise NbtError("bad tag type")


def read(data: bytes, skip=frozenset()) -> tuple[str, dict]:
    """Uncompressed NBT bytes -> (root name, root compound). Compound entries named in `skip` (at any depth) are
    checked and walked but left out of the result."""
    r = _Reader(data, frozenset(skip))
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
        out.write(struct.pack(f">i{len(v)}b", len(v), *v))        # signed, as read() returns them
    else:
        raise NbtError("bad tag type")


def write_gzip(root: dict, name: str = "") -> bytes:
    """{name: (type, value)} root compound -> gzip NBT bytes (mtime 0: the same input gives the same file)."""
    out = io.BytesIO()
    out.write(b"\x0a")
    _write(out, STRING, name)
    _write(out, COMPOUND, root)
    return gzip.compress(out.getvalue(), mtime=0)
