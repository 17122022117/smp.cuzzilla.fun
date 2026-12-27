#!/usr/bin/env python3
"""Animal stacks (smp-polish Herds, docs/DECISIONS.md § Animals that stand together) back into single animals, in a saved
world and without the plugin: for the world download (archive_world.py), whose players have vanilla Minecraft.

unstack_herds.py <region file in an entities/ folder> <out file>      (the input is only read)

A stack is one animal with the others whole in its data (BukkitValues "smp:herd": a list of gzipped entity NBT). Here they
become entities of their own on the same spot, as they went in; chicken egg timers come from "smp:herd-eggs".
Everything else in the file is copied byte for byte.
"""
import gzip
import struct
import sys
import zlib
from pathlib import Path

HERD, OURS = "smp:herd", ("smp:herd", "smp:herd-ids", "smp:herd-kind", "smp:herd-eggs", "smp:herd-self")
SECTOR = 4096


class Reader:
    """NBT to (type, value): compounds are dicts, lists (element type, [values]), arrays their raw bytes."""

    def __init__(self, data: bytes):
        self.d, self.i = data, 0

    def num(self, fmt: str):
        v = struct.unpack_from(">" + fmt, self.d, self.i)[0]
        self.i += struct.calcsize(fmt)
        return v

    def raw(self, n: int) -> bytes:
        self.i += n
        return self.d[self.i - n:self.i]

    def string(self) -> bytes:
        return self.raw(self.num("H"))

    def value(self, t: int):
        if t in NUMBERS:
            return self.num(NUMBERS[t])
        if t in ARRAYS:
            return self.raw(self.num("i") * ARRAYS[t])
        if t == 8:
            return self.string()
        if t == 9:
            of, n = self.num("b"), self.num("i")
            return of, [self.value(of) for _ in range(n)]
        if t == 10:
            out = {}
            while (k := self.num("b")) != 0:
                name = self.string().decode("utf-8", "surrogatepass")
                out[name] = (k, self.value(k))
            return out
        raise ValueError(f"NBT type {t}")


NUMBERS = {1: "b", 2: "h", 3: "i", 4: "q", 5: "f", 6: "d"}
ARRAYS = {7: 1, 11: 4, 12: 8}


def dump(t: int, v) -> bytes:
    if t in NUMBERS:
        return struct.pack(">" + NUMBERS[t], v)
    if t in ARRAYS:
        return struct.pack(">i", len(v) // ARRAYS[t]) + v
    if t == 8:
        return struct.pack(">H", len(v)) + v
    if t == 9:
        return struct.pack(">bi", v[0], len(v[1])) + b"".join(dump(v[0], x) for x in v[1])
    out = b""
    for name, (k, x) in v.items():
        n = name.encode("utf-8", "surrogatepass")
        out += struct.pack(">bH", k, len(n)) + n + dump(k, x)
    return out + b"\0"


def parse(data: bytes) -> dict:
    r = Reader(data)
    if r.num("b") != 10:
        raise ValueError("not an NBT compound")
    r.string()
    return r.value(10)


def unstack(root: dict) -> int:
    """Every stack in one chunk's entities apart, in place. Returns how many animals came out."""
    kind, (of, entities) = root.get("Entities", (9, (10, [])))
    if of != 10:
        return 0
    came = []
    for e in entities:
        own = e.get("BukkitValues", (10, {}))[1]
        if HERD not in own:
            continue
        eggs = own.get("smp:herd-eggs", (11, b""))[1]
        eggs = struct.unpack(f">{len(eggs) // 4}i", eggs)
        for i, blob in enumerate(own[HERD][1][1]):
            a = parse(gzip.decompress(blob))
            a.pop("DataVersion", None)
            x, y, z = e["Pos"][1][1]
            # not two on exactly the same point: those never push each other apart
            a["Pos"] = (9, (6, [x + (i % 5 - 2) * 0.01, y, z + (i // 5 % 5 - 2) * 0.01]))
            a["Motion"] = (9, (6, [0.0, 0.0, 0.0]))
            if i < len(eggs):
                a["EggLayTime"] = (3, eggs[i])
            came.append(a)
        for k in OURS:
            own.pop(k, None)
        if not own:
            e.pop("BukkitValues")
    entities.extend(came)
    return len(came)


def region(src: Path) -> tuple[bytes, int]:
    """The region file with every stack apart, and how many animals came out (0: the bytes are the input's)."""
    data = src.read_bytes()
    if len(data) < 2 * SECTOR:
        return data, 0
    chunks, total = {}, 0
    for i in range(1024):
        loc = struct.unpack_from(">I", data, 4 * i)[0]
        if not loc:
            continue
        at = (loc >> 8) * SECTOR
        size, how = struct.unpack_from(">IB", data, at)
        body = data[at + 5:at + 4 + size]
        if how & 0x80:                                   # too big for the region file: beside it
            rx, rz = map(int, src.name.split(".")[1:3])
            body = (src.parent / f"c.{rx * 32 + i % 32}.{rz * 32 + i // 32}.mcc").read_bytes()
        raw = {1: gzip.decompress, 2: zlib.decompress, 3: bytes}.get(how & 0x7F, lambda b: None)(body)
        if raw is None or HERD.encode() not in raw:
            chunks[i] = data[at:at + 4 + size]
            continue
        root = parse(raw)
        total += unstack(root)
        packed = zlib.compress(b"\x0a\0\0" + dump(10, root))
        if len(packed) + 5 > 255 * SECTOR:
            raise ValueError(f"{src}: chunk {i} grew past a region file's limit")
        chunks[i] = struct.pack(">IB", len(packed) + 1, 2) + packed
    if not total:
        return data, 0
    head, times, body, sector = bytearray(SECTOR), data[SECTOR:2 * SECTOR], b"", 2
    for i, c in chunks.items():
        n = -(-len(c) // SECTOR)
        struct.pack_into(">I", head, 4 * i, sector << 8 | n)
        body += c + bytes(n * SECTOR - len(c))
        sector += n
    return bytes(head) + times + body, total


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    out, n = region(Path(sys.argv[1]))
    Path(sys.argv[2]).write_bytes(out)
    print(f"{n} animals came out")
