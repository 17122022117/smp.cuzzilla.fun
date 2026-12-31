"""Four of Brawl's masks are faces worn by Minecraft accounts (docs/BRAWL-PLAN.md): the game knows them by the id of their
texture at Mojang (config.yml `brawl.masks`), and nothing of them is in this repo.

The page may only load from our own origin, so the client asks us, like for a player's skin: GET /skins/<uuid>.png with the
uuid of the mask's head (Brawl.java: the name uuid of "brawl:<fighter>"). We fetch the picture from Mojang once and keep it.
A texture's id is the sha256 of its file, so what comes back is checked against it.
"""
from __future__ import annotations

import asyncio
import hashlib
import logging
import time

import aiohttp
from aiohttp import web

log = logging.getLogger("smpgate.masks")

RETRY = 60       # seconds
SOURCE = "https://textures.minecraft.net/texture/"
# the same as brawl.masks in smp/polish/src/main/resources/config.yml (test_masks.py compares them)
TEXTURES = {
    "spider": "f61a49541a836aa8f4f76e0d4cb2ff04888c62f9411ea10cbacf1f2a54424240",
    "enderman": "a09b5595f76c94e9987122d39a6ae5050e871088d1f291bfd1fab867ad6e95fb",
    "blaze": "d06e342f90ec538aaa1552b224f264a040840902e126d91ece6139aa5b3c7cc3",
    "cactus": "ed6767dfcf7fb9204b396794615328abbf648e66082d907b9f60dcaabe19e2b1",
}


def head(fighter: str) -> str:
    """Java's UUID.nameUUIDFromBytes("brawl:<fighter>"), as the client writes it."""
    h = bytearray(hashlib.md5(f"brawl:{fighter}".encode()).digest())
    h[6] = h[6] & 0x0F | 0x30
    h[8] = h[8] & 0x3F | 0x80
    return h.hex()


HEADS = {head(f): t for f, t in TEXTURES.items()}


class Masks:
    def __init__(self, folder, source: str = SOURCE):
        self.folder, self.source = folder, source
        self._locks: dict[str, asyncio.Lock] = {}
        self._again: dict[str, float] = {}      # after a failure: not before this time (/skins is open to anybody)

    async def picture(self, texture: str) -> bytes | None:
        """The PNG, from our disk or from Mojang; None if it can't be had right now."""
        path = self.folder / f"{texture}.png"
        async with self._locks.setdefault(texture, asyncio.Lock()):      # four players ask at once: one download
            if path.is_file():
                data = path.read_bytes()
                if hashlib.sha256(data).hexdigest() == texture:
                    return data
            if time.monotonic() < self._again.get(texture, 0):
                return None
            self._again[texture] = time.monotonic() + RETRY
            try:
                async with aiohttp.ClientSession(timeout=aiohttp.ClientTimeout(total=8)) as s, s.get(self.source + texture, allow_redirects=False) as r:
                    data = await r.content.read(65536) if r.status == 200 else b""
                    while not r.content.at_eof() and len(data) <= 65536:
                        data += await r.content.read(65536)
            except (aiohttp.ClientError, TimeoutError, OSError) as e:
                log.warning("mask %s: %s", texture[:12], e)
                return None
            if hashlib.sha256(data).hexdigest() != texture:
                log.warning("mask %s: not the picture asked for", texture[:12])
                return None
            self.folder.mkdir(parents=True, exist_ok=True)
            tmp = path.with_suffix(".tmp")
            tmp.write_bytes(data)
            tmp.replace(path)
            return data

    async def fetch_all(self) -> None:
        await asyncio.gather(*(self.picture(t) for t in HEADS.values()))


async def answer(request: web.Request, uid: str, ext: str) -> web.Response:
    """For skins.get: a mask's head asks like a player's. Without a login, like every skin: the client fetches them without
    cookies. Nothing can be chosen from outside: only the four heads above lead here, each to one picture of a known sha256."""
    if ext == "json":
        return web.json_response({"model": "classic"})
    data = await request.app["masks"].picture(HEADS[uid])
    if data is None:
        raise web.HTTPServiceUnavailable()
    return web.Response(body=data, content_type="image/png", headers={"Cache-Control": "public, max-age=86400"})


def setup(app: web.Application) -> None:
    from .skins import skin_dir
    app["masks"] = Masks(skin_dir(app) / "masks")
