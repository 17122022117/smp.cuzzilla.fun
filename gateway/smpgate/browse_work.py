"""The Browse screen's heavy work (browse_schem.py): other people's pictures and schematics, turned into our own copies.

In a process of its own: one job at a time, at low priority, with a memory and a processor limit. The gateway carries every game connection,
and a big schematic keeps Python busy for seconds; here it can't hold anybody up, and a file that breaks it breaks only this process. It
starts with the first job and goes away after a minute without one, so it costs nothing while nobody browses. The members' own uploads have
their own worker (uploads.py) and never wait for this one.
"""
from __future__ import annotations

import asyncio
import io
import multiprocessing
import os
import time
from collections import Counter
from concurrent.futures import ProcessPoolExecutor
from concurrent.futures.process import BrokenProcessPool

CARD, FULL = (320, 180), (640, 360)
MOST_PIXELS = 2048 * 2048         # a PNG or WebP is decoded whole (a 2560x1440 screenshot still fits)
MOST_JPEG = 4096 * 4096           # shrunk while it is read, but a progressive one is held whole first: 16 MP = 90 to 140 MB, 67 MP = 230
MEMORY = 768 * 1024 * 1024        # address space of the process, not what it really uses
IDLE = 60
JOB_SECONDS = 30
WAITING = 40                      # jobs in the queue: more than a page of pictures means something is wrong


# ---------------------------------------------------------------- the jobs (run in the other process)
def _begin() -> None:
    import resource
    import signal
    signal.signal(signal.SIGINT, signal.SIG_IGN)                     # Ctrl-C is the gateway's
    os.nice(10)
    resource.setrlimit(resource.RLIMIT_AS, (MEMORY, MEMORY))


def pictures(data: bytes) -> tuple[bytes, bytes] | None:
    """(card size, detail size) as PNG with a palette (a third of the bytes of full colour), or None: not a picture we take."""
    from PIL import Image, ImageOps
    try:
        with Image.open(io.BytesIO(data), formats=["PNG", "JPEG", "WEBP"]) as im:
            w, h = im.size
            if im.format == "JPEG":
                if w * h > MOST_JPEG:
                    return None
                im.draft("RGB", FULL)
            if im.size[0] * im.size[1] > MOST_PIXELS or min(w, h) < 16:
                return None
            full = ImageOps.fit(im.convert("RGB"), FULL, Image.Resampling.BILINEAR)
        out = []
        for picture in (full.resize(CARD, Image.Resampling.BOX), full):
            b = io.BytesIO()
            picture.quantize(128, method=Image.Quantize.FASTOCTREE).save(b, "PNG")
            out.append(b.getvalue())
        return out[0], out[1]
    except Exception:  # noqa: BLE001 - whatever is wrong with it, that card has no picture
        return None


# names a block had in older versions; the game knows only the new ones, and a block it doesn't know is simply missing in the guide
RENAMED = {"grass_path": "dirt_path", "grass": "short_grass", "chain": "iron_chain", "sign": "oak_sign", "wall_sign": "oak_wall_sign"}
SIDES = ("north", "east", "south", "west")


def todays(name: str, props: dict, data_version: int) -> tuple[str, dict]:
    """One block of an older schematic under today's name (the few renames since 1.13, where Litematica files begin)."""
    short = name.removeprefix("minecraft:")
    if short in RENAMED:
        return "minecraft:" + RENAMED[short], props
    if short == "stone_slab" and 0 < data_version < 1952:            # 1.14 split it: the old one is the smooth one
        return "minecraft:smooth_stone_slab", props
    if short == "cauldron" and "level" in props:                      # 1.17: one with water is a block of its own
        return ("minecraft:cauldron", {}) if props["level"] == "0" else ("minecraft:water_cauldron", props)
    if short.endswith("_wall") and any(props.get(s) in ("true", "false") for s in SIDES):      # 1.16: low, tall or none
        return name, {k: {"true": "low", "false": "none"}.get(v, v) if k in SIDES else v for k, v in props.items()}
    return name, props


def most_used(s: dict, most: int = 3) -> list:
    """[["minecraft:stone_bricks", 412], ...] of a parsed schematic: what a card without a picture shows."""
    from . import schematics
    n: Counter = Counter()
    for r in s["regions"]:
        size = abs(r["size"][0] * r["size"][1] * r["size"][2])
        for i, c in Counter(schematics.unpack(r["states"], schematics.bits_for(len(r["palette"])), size)).items():
            n[r["palette"][i][0]] += c
    for a in schematics.AIR:
        n.pop(a, None)
    return [[name, c] for name, c in n.most_common(most)]


def schematic(data: bytes, title: str) -> tuple[dict | None, bytes, str]:
    """A file from outside -> (what schematics.about says + "top", our own encoding, "") or (None, b"", why not)."""
    from . import schematics
    s, problem = schematics.parse(data, title)
    if problem:
        return None, b"", problem
    s["name"] = schematics.clean_name(title)
    for r in s["regions"]:
        r["palette"] = [todays(n, p, s["data_version"]) for n, p in r["palette"]]
        r["name"] = ""
    return {**schematics.about(s), "top": most_used(s)}, schematics.encode(s), ""


def top_of(stored: bytes) -> list:
    from . import schematics
    s, _ = schematics.parse(stored)
    return most_used(s) if s else []


# ---------------------------------------------------------------- the process, seen from the gateway
class Overloaded(Exception):
    """Too much is waiting already, or this job was given up."""


class Worker:
    def __init__(self) -> None:
        self.pool: ProcessPoolExecutor | None = None
        self.turn = asyncio.Lock()
        self.waiting = 0
        self.used = 0.0
        self.idle: asyncio.Task | None = None

    async def run(self, fn, *args):
        if self.waiting >= WAITING:
            raise Overloaded("too much is waiting")
        self.waiting += 1
        try:
            async with self.turn:
                if self.pool is None:
                    self.pool = ProcessPoolExecutor(1, mp_context=multiprocessing.get_context("spawn"), initializer=_begin)
                if self.idle is None or self.idle.done():
                    self.idle = asyncio.create_task(self._rest())
                try:
                    return await asyncio.wait_for(asyncio.get_running_loop().run_in_executor(self.pool, fn, *args), JOB_SECONDS)
                except (BrokenProcessPool, asyncio.TimeoutError) as e:
                    self._kill()
                    raise Overloaded(type(e).__name__) from e
                except asyncio.CancelledError:                       # the gateway stops, or nobody waits any more
                    self._kill()
                    raise
        finally:
            self.waiting -= 1
            self.used = time.monotonic()

    async def _rest(self) -> None:
        while self.pool is not None:
            await asyncio.sleep(IDLE / 4)
            if not self.waiting and time.monotonic() - self.used > IDLE:
                self._kill()

    def _kill(self) -> None:
        pool, self.pool = self.pool, None
        if pool is not None:
            for p in list((pool._processes or {}).values()):         # shutdown() alone would wait for a job that never ends
                p.kill()
            pool.shutdown(wait=False, cancel_futures=True)

    def stop(self) -> None:
        if self.idle is not None:
            self.idle.cancel()
        self._kill()
