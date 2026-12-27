"""A block canvas for the title-screen sets: numpy voxels, a few building tools, and the export to vanilla structure files.

Coordinates are world coordinates; the canvas spans x, z in [-R, R) and y in [Y0, Y0 + H). 0 = "don't place anything"
(the world's own air or water stays). Everything is seeded: the same code gives the same set, block for block.
"""
from __future__ import annotations

import gzip
import struct
from pathlib import Path

import numpy as np

SEE_THROUGH = ("air", "glass", "water", "leaves", "fence", "wall", "slab", "stairs", "lantern", "torch", "chain", "bars", "pane",
               "carpet", "trapdoor", "door", "grass", "fern", "rod", "button", "vine", "moss_carpet", "bush", "sign", "kelp",
               "candle", "campfire", "flower", "roots", "scaffolding", "ladder", "beacon", "cobweb", "litter", "seagrass")


class Canvas:
    def __init__(self, radius: int = 256, y0: int = 40, height: int = 176, seed: int = 1):
        self.R, self.Y0, self.H = radius, y0, height
        self.v = np.zeros((2 * radius, height, 2 * radius), dtype=np.uint16)
        self.names = [""]
        self.ids = {"": 0}
        self.rng = np.random.default_rng(seed)

    # ---- basics
    def id(self, block: str) -> int:
        if block not in self.ids:
            self.ids[block] = len(self.names)
            self.names.append(block)
        return self.ids[block]

    def set(self, x, y, z, block: str) -> None:
        x, y, z = int(x) + self.R, int(y) - self.Y0, int(z) + self.R
        if 0 <= x < 2 * self.R and 0 <= y < self.H and 0 <= z < 2 * self.R:
            self.v[x, y, z] = self.id(block)

    def get(self, x, y, z) -> str:
        x, y, z = int(x) + self.R, int(y) - self.Y0, int(z) + self.R
        if 0 <= x < 2 * self.R and 0 <= y < self.H and 0 <= z < 2 * self.R:
            return self.names[self.v[x, y, z]]
        return ""

    def box(self, x0, y0, z0, x1, y1, z1, block) -> None:
        """Filled box, corners included, any order. `block`: a name, or a list to mix at random."""
        (x0, x1), (y0, y1), (z0, z1) = (sorted((int(a), int(b))) for a, b in ((x0, x1), (y0, y1), (z0, z1)))
        s = (slice(max(0, x0 + self.R), max(0, x1 + self.R + 1)), slice(max(0, y0 - self.Y0), max(0, y1 - self.Y0 + 1)),
             slice(max(0, z0 + self.R), max(0, z1 + self.R + 1)))
        part = self.v[s]
        if part.size:
            part[...] = self.mix(block, part.shape)

    def mix(self, block, shape):
        if isinstance(block, str):
            return self.id(block)
        return self.rng.choice(np.array([self.id(b) for b in block], dtype=np.uint16), size=shape)

    def where(self, mask, block) -> None:
        """mask: boolean array of the canvas' shape."""
        n = int(mask.sum())
        self.v[mask] = self.mix(block, n)

    def grid(self):
        """(x, z) world coordinates as two (2R, 2R) float arrays."""
        a = np.arange(-self.R, self.R, dtype=np.float32)
        return np.meshgrid(a, a, indexing="ij")

    # ---- noise and terrain
    def noise(self, scale: float, octaves: int = 4, gain: float = 0.5) -> np.ndarray:
        """Smooth value noise in about [-1, 1] over (x, z)."""
        n = 2 * self.R
        out, amp, total = np.zeros((n, n), np.float32), 1.0, 0.0
        for o in range(octaves):
            s = max(2.0, scale / 2 ** o)
            m = int(n / s) + 3
            g = self.rng.uniform(-1, 1, (m, m)).astype(np.float32)
            t = np.arange(n) / s
            i = t.astype(int)
            f = (t - i).astype(np.float32)
            f = f * f * f * (f * (f * 6 - 15) + 10)
            a = g[i][:, i] * (1 - f)[None, :] + g[i][:, i + 1] * f[None, :]
            b = g[i + 1][:, i] * (1 - f)[None, :] + g[i + 1][:, i + 1] * f[None, :]
            out += amp * (a * (1 - f)[:, None] + b * f[:, None])
            total += amp
            amp *= gain
        return out / total * 1.6

    def ridges(self, scale: float, octaves: int = 5) -> np.ndarray:
        """Ridged noise in [0, 1]: mountain crests."""
        out, amp, total = 0.0, 1.0, 0.0
        for o in range(octaves):
            out = out + amp * (1 - np.abs(np.clip(self.noise(scale / 2 ** o, 1), -1, 1))) ** 2
            total += amp
            amp *= 0.5
        return out / total

    def terrain(self, h: np.ndarray, top, under, rock, snow_from: int = 999, steep: float = 1.6, snow="snow_block") -> np.ndarray:
        """Fills columns up to the height map: `top` cover on gentle ground, `rock` on steep faces. Returns int heights."""
        hi = np.clip(np.round(h), self.Y0, self.Y0 + self.H - 2).astype(int)
        gx, gz = np.gradient(h)
        slope = np.hypot(gx, gz)
        jitter = self.noise(9, 2)
        cliff = slope + jitter * 0.35 > steep
        n = 2 * self.R
        ys = np.arange(self.Y0, self.Y0 + self.H)
        low = np.minimum.reduce([np.roll(hi, s, a) for a in (0, 1) for s in (1, -1)])     # only the shell you can see
        bottom = np.minimum(low, hi) - 4
        depth = hi[:, None, :] - ys[None, :, None]
        body = (depth >= 0) & (ys[None, :, None] >= bottom[:, None, :])
        self.where(body, rock)
        soil = body & (depth < 4) & ~cliff[:, None, :]
        self.where(soil, under)
        self.where(body & (depth == 0) & ~cliff[:, None, :], top)
        cap = (hi + jitter * 7 > snow_from) & (slope < steep * 1.7)
        self.where(body & (depth == 0) & cap[:, None, :], snow)
        self.h, self.slope = hi, slope
        assert hi.shape == (n, n)
        return hi

    def ground(self, x, z) -> int:
        return int(self.h[int(np.clip(int(x) + self.R, 0, 2 * self.R - 1)), int(np.clip(int(z) + self.R, 0, 2 * self.R - 1))])

    def flatten(self, x0, z0, x1, z1, y) -> None:
        self.h[int(x0) + self.R:int(x1) + self.R + 1, int(z0) + self.R:int(z1) + self.R + 1] = y

    # ---- plants
    def spruce(self, x, z, y, height: int, leaf="spruce_leaves[persistent=true]", log="spruce_log", lean: float = 1.0) -> None:
        r0 = height * 0.2 * lean + 0.7
        for k in range(height - 1):
            self.set(x, y + k, z, log)
        start = max(1, int(height * self.rng.uniform(0.1, 0.24)))
        for k in range(start, height + 1):
            t = (k - start) / max(1, height - start)
            r = r0 * (1 - t) ** 0.85 * (1.0 if (k - start) % 3 == 0 else 0.72 if (k - start) % 3 == 1 else 0.5) + 0.25
            r = 0 if k >= height - 1 else max(r, 1.0)              # a one-block tip, no bare trunk under it
            for dx in range(-int(r + 1), int(r + 2)):
                for dz in range(-int(r + 1), int(r + 2)):
                    if dx * dx + dz * dz <= r * r and (dx or dz or k >= height - 1) and self.get(x + dx, y + k, z + dz) == "":
                        self.set(x + dx, y + k, z + dz, leaf)

    def forest(self, density: np.ndarray, lo: int, hi: int, count: int, min_r: float = 0, max_slope: float = 1.9,
               leaf="spruce_leaves[persistent=true]", log="spruce_log", gap: int = 3) -> int:
        """`count` tries at random; density: (2R, 2R) in 0..1. Trees keep `gap` blocks apart."""
        taken = np.zeros((2 * self.R // gap + 1,) * 2, bool)
        n = 0
        for _ in range(count):
            i, j = self.rng.integers(4, 2 * self.R - 4, 2)
            x, z = i - self.R, j - self.R
            if self.rng.random() > density[i, j] or self.slope[i, j] > max_slope or taken[i // gap, j // gap] or np.hypot(x, z) < min_r:
                continue
            y = self.h[i, j]
            if self.get(x, y + 1, z) != "" or self.get(x, y, z) == "":
                continue
            taken[i // gap, j // gap] = True
            self.spruce(x, z, y + 1, int(self.rng.integers(lo, hi + 1)), leaf, log)
            n += 1
        return n

    # ---- shapes
    def disc(self, cx, y, cz, r, block, r_in: float = -1.0) -> None:
        for dx in range(-int(r + 1), int(r + 2)):
            for dz in range(-int(r + 1), int(r + 2)):
                d = np.hypot(dx, dz)
                if r_in < d <= r:
                    self.set(cx + dx, y, cz + dz, block if isinstance(block, str) else self.pick(block))

    def pick(self, blocks):
        return blocks[int(self.rng.integers(len(blocks)))]

    def line(self, a, b, block, thick: float = 0.0) -> None:
        a, b = np.array(a, float), np.array(b, float)
        for t in np.linspace(0, 1, int(np.abs(b - a).max() * 2) + 2):
            p = a + (b - a) * t
            self.set(*np.floor(p + 0.5), block)

    # ---- export
    def hollow(self) -> int:
        """Drops blocks nobody can see (all six neighbours opaque), so the server places and lights less."""
        opaque = np.array([False] + [not any(s in n.split("[")[0] for s in SEE_THROUGH) for n in self.names[1:]])[self.v]
        inside = opaque.copy()
        for axis in range(3):
            for s in (1, -1):
                inside &= np.roll(opaque, s, axis)
        inside[[0, -1]] = inside[:, [0, -1]] = inside[:, :, [0, -1]] = False
        deep = inside.copy()                       # keep one hidden layer: light must not shine through a one-block skin
        for axis in range(3):
            for s in (1, -1):
                deep &= np.roll(inside, s, axis)
        self.v[deep] = 0
        return int(deep.sum())

    def export(self, folder: Path, data_version: int, tile: int = 64) -> list[tuple[str, int, int, int]]:
        """One gzipped vanilla structure file per tile that has blocks; returns (name, x, y, z) to place them."""
        folder.mkdir(parents=True, exist_ok=True)
        out = []
        for i in range(0, 2 * self.R, tile):
            for k in range(0, 2 * self.R, tile):
                part = self.v[i:i + tile, :, k:k + tile]
                x, y, z = np.nonzero(part)
                if not len(x):
                    continue
                used, state = np.unique(part[x, y, z], return_inverse=True)
                rec = np.zeros(len(x), dtype=[("a", "S1"), ("an", ">u2"), ("ak", "S5"), ("s", ">i4"), ("b", "S1"), ("bn", ">u2"),
                                              ("bk", "S3"), ("t", "S1"), ("n", ">i4"), ("p", ">i4", 3), ("e", "S1")])
                rec["a"], rec["an"], rec["ak"], rec["s"] = b"\x03", 5, b"state", state
                rec["b"], rec["bn"], rec["bk"], rec["t"], rec["n"] = b"\x09", 3, b"pos", b"\x03", 3
                rec["p"] = np.stack([x, y, z], 1)
                name = f"t{i // tile}_{k // tile}"
                body = (b"\x0a\0\0" + _int("DataVersion", data_version) + _list_int("size", part.shape)
                        + b"\x09" + _s("entities") + b"\x0a" + struct.pack(">i", 0)
                        + b"\x09" + _s("palette") + b"\x0a" + struct.pack(">i", len(used))
                        + b"".join(_state(self.names[u]) for u in used)
                        + b"\x09" + _s("blocks") + b"\x0a" + struct.pack(">i", len(rec)) + rec.tobytes() + b"\0")
                (folder / f"{name}.nbt").write_bytes(gzip.compress(body, 3, mtime=0))
                out.append((name, i - self.R, self.Y0, k - self.R))
        return out


def _s(t: str) -> bytes:
    b = t.encode()
    return struct.pack(">H", len(b)) + b


def _int(name: str, v: int) -> bytes:
    return b"\x03" + _s(name) + struct.pack(">i", v)


def _list_int(name: str, vals) -> bytes:
    return b"\x09" + _s(name) + b"\x03" + struct.pack(">i", len(vals)) + struct.pack(f">{len(vals)}i", *vals)


def _state(block: str) -> bytes:                       # 26.3 spells the palette keys "id" and "properties"
    name, _, props = block.partition("[")
    b = b"\x08" + _s("id") + _s(name if ":" in name else "minecraft:" + name)
    if props:
        b += b"\x0a" + _s("properties")
        for kv in props.rstrip("]").split(","):
            k, v = kv.split("=")
            b += b"\x08" + _s(k) + _s(v)
        b += b"\0"
    return b + b"\0"
